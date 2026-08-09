package com.example.demo.engine;

import com.example.demo.data.ReferenceData;
import com.example.demo.decision.AuditRecord;
import com.example.demo.decision.Decision;
import com.example.demo.decision.Decision.DecisionType;
import com.example.demo.engine.Rules.Rule;
import com.example.demo.llm.LlmClient;
import com.example.demo.model.Order;
import com.example.demo.state.FreezeLedger.FreezeRecord;
import com.example.demo.state.StateStores;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 对每个订单跑有序规则链（责任链模式）：第一条产出决定的规则胜出；若全部弃权则该单干净、放行。
 * 每次放行都要过一道独立的 {@link #assertReleaseSafe} 护栏——这样即便某条规则有 bug，
 * 也绝不会静默超发（fail-closed）。决定产出后再落有状态副作用：冻结登记、放行额度累计。
 *
 * <p>引擎是确定性的、逐单零外部 I/O（除可选的落盘账本），所以能低成本扩展到大队列。
 * LLM 只用来叙述"已经做好的决定"，绝不参与做决定。
 */
public final class TriageEngine {

    /**
     * 链的顺序即优先级：冻结态与铁律检查（去重、筛查）在前，然后是资格、资金、金额、限额、打款。
     * "下周改一条规则" = 在这里增删 / 重排一个条目。
     */
    private static final List<Rule> DEFAULT_CHAIN = List.of(
            new Rules.FrozenStateRule(),
            new Rules.DedupRule(),
            new Rules.ScreeningRule(),
            new Rules.AssetNetworkRule(),
            new Rules.CustomerStatusRule(),
            new Rules.FundsReceivedRule(),
            new Rules.AmountQuoteRule(),
            new Rules.LimitRule(),
            new Rules.TravelRuleRule(),
            new Rules.PayoutNameRule());

    /** 跨资产价值比较的容差，仅吸收浮点/舍入噪声。 */
    private static final BigDecimal VALUE_EPSILON = new BigDecimal("0.000001");

    private final List<Rule> chain;
    private final ReferenceData reference;
    private final LlmClient llm;
    private final Instant now;
    private final String runId;
    private final StateStores stateStores;

    public TriageEngine(ReferenceData reference, LlmClient llm, Instant now, String runId) {
        this(DEFAULT_CHAIN, reference, llm, now, runId, StateStores.inMemory());
    }

    public TriageEngine(List<Rule> chain, ReferenceData reference, LlmClient llm,
                        Instant now, String runId, StateStores stateStores) {
        this.chain = List.copyOf(chain);
        this.reference = reference;
        this.llm = llm;
        this.now = now;
        this.runId = runId;
        this.stateStores = stateStores;
    }

    /** 用引擎配置的账本处理整个队列（同一批共享幂等 / 冻结 / 额度状态）。 */
    public List<AuditRecord> runQueue(List<Order> orders) {
        List<AuditRecord> records = new ArrayList<>(orders.size());
        for (Order order : orders) {
            records.add(triage(order, stateStores));
        }
        return records;
    }

    /** 对单个订单跑规则链，落副作用，返回其审计记录。 */
    public AuditRecord triage(Order order, StateStores stores) {
        TriageContext ctx = new TriageContext(order, reference, now, stores);

        Decision decision = null;
        for (Rule rule : chain) {
            Optional<Decision> result = rule.evaluate(ctx);
            if (result.isPresent()) {
                decision = result.get();
                break;
            }
        }
        if (decision == null) {
            decision = completeDecision();
        }

        if (decision.type() == DecisionType.COMPLETE) {
            assertReleaseSafe(order); // fail-closed 的铁律兜底（同资产 + 跨资产价值）
        }
        applyStateEffects(order, decision, stores);

        String explanation = llm.narrate(order, decision);
        return new AuditRecord(order.orderId(), order.type(), decision, explanation, now, runId);
    }

    private static Decision completeDecision() {
        return Decision.of(DecisionType.COMPLETE, "TriageEngine")
                .reason("All checks passed — safe to execute.")
                .policy("全部策略检查通过")
                .build();
    }

    /**
     * 决定产出后的有状态副作用：冻结的单登记进冻结账本（供跨运行保持冻结、供人工解冻）；
     * 放行的单把美元价值累计进月度额度账本（供后续单的累计限额判断）。
     */
    private void applyStateEffects(Order order, Decision decision, StateStores stores) {
        switch (decision.type()) {
            case FREEZE -> stores.freezes().freeze(
                    new FreezeRecord(order.orderId(), decision.reason(), now));
            case COMPLETE -> Rules.usdValue(reference, order).ifPresent(usd ->
                    stores.spend().record(order.customerId(), Rules.monthOf(now), usd));
            default -> {
                // 其它决定不动状态。
            }
        }
    }

    /**
     * 铁律 1（"放款绝不超过已确认到账"）的独立兜底。既做同资产不变量，也用参考汇率做跨资产
     * 价值比较（放款价值 ≤ 到账价值）；无汇率时退回同资产检查。任一不成立即抛错转人工，绝不放行。
     */
    private void assertReleaseSafe(Order order) {
        switch (order.type()) {
            case OFF_RAMP -> {
                // 同资产：放出的加密币不得超过已确认到账的加密币。
                if (order.deposit() == null || order.deposit().observedAmount() == null
                        || order.quotedCryptoAmount() == null
                        || order.quotedCryptoAmount().compareTo(order.deposit().observedAmount()) > 0) {
                    throw new IllegalStateException(
                            "Guardrail: off_ramp release exceeds confirmed deposit for " + order.orderId());
                }
                // 跨资产：法币打款价值不得超过加密币到账价值。
                BigDecimal payoutUsd = order.payout() == null ? null : order.payout().amount();
                Optional<BigDecimal> confirmedUsd = reference.toUsd(order.asset(), order.deposit().observedAmount());
                if (payoutUsd != null && confirmedUsd.isPresent()
                        && payoutUsd.subtract(confirmedUsd.get()).compareTo(VALUE_EPSILON) > 0) {
                    throw new IllegalStateException(
                            "Guardrail: off_ramp payout value exceeds confirmed value for " + order.orderId());
                }
            }
            case ON_RAMP -> {
                if (!"received".equalsIgnoreCase(order.fiatStatus())) {
                    throw new IllegalStateException(
                            "Guardrail: on_ramp completing without received fiat for " + order.orderId());
                }
                // 跨资产：发出的加密币价值不得超过已收法币价值。
                Optional<BigDecimal> releasedUsd = reference.toUsd(order.asset(), order.quotedCryptoAmount());
                BigDecimal fiatUsd = order.fiatAmountUsd();
                if (releasedUsd.isPresent() && fiatUsd != null
                        && releasedUsd.get().subtract(fiatUsd).compareTo(VALUE_EPSILON) > 0) {
                    throw new IllegalStateException(
                            "Guardrail: on_ramp release value exceeds received fiat for " + order.orderId());
                }
            }
            case WITHDRAWAL -> {
                // 本练习无钱包余额数据，没有可断言的数值。
            }
        }
    }
}
