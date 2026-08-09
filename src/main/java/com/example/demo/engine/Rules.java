package com.example.demo.engine;

import com.example.demo.config.PolicyConstants;
import com.example.demo.data.ReferenceData;
import com.example.demo.decision.Decision;
import com.example.demo.model.Order;
import com.example.demo.model.Reference.AddressRisk;
import com.example.demo.model.Reference.AssetSpec;
import com.example.demo.model.Reference.Customer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

import static com.example.demo.decision.Decision.DecisionType.ESCALATE_COMPLIANCE;
import static com.example.demo.decision.Decision.DecisionType.FREEZE;
import static com.example.demo.decision.Decision.DecisionType.HOLD;
import static com.example.demo.decision.Decision.DecisionType.MANUAL_REVIEW;
import static com.example.demo.decision.Decision.DecisionType.OPS_RECOVERY;
import static com.example.demo.decision.Decision.DecisionType.REJECT;
import static com.example.demo.decision.Decision.DecisionType.REQUOTE;
import static com.example.demo.model.OrderType.OFF_RAMP;
import static com.example.demo.model.OrderType.ON_RAMP;
import static com.example.demo.model.Reference.RiskCategory.DARKNET;
import static com.example.demo.model.Reference.RiskCategory.MIXER;
import static com.example.demo.model.Reference.RiskCategory.SANCTIONED;
import static com.example.demo.model.Reference.RiskCategory.UNKNOWN;

/**
 * 规则目录。每条规则是一个职责单一的小单元，检查共享的 {@link TriageContext}，
 * 要么产出一个 {@link Decision}（短路整条链），要么弃权（{@code Optional.empty()}）。
 * 对某类订单不适用的规则直接弃权——异构队列就是靠这一点处理的，引擎里无需按类型分支。
 *
 * <p>顺序很重要，由 {@link TriageEngine} 里的链定义；铁律类规则（去重、筛查）排在最前，
 * 让资金安全优先于便利。
 */
public final class Rules {

    private Rules() {
    }

    /** 单条分诊检查。实现无状态、无副作用（幂等登记除外）。 */
    public interface Rule {

        /** 规则名，写进审计记录的 {@code matchedRule}，便于追溯是哪条规则下的判断。 */
        String name();

        /**
         * 检查订单：命中则返回一个 {@link Decision} 并短路整条链；不适用或未命中则返回空。
         *
         * @param ctx 只读上下文（订单 + 参考数据 + 固定时刻 + 幂等账本）
         * @return 命中的决定，或 {@code Optional.empty()} 表示弃权
         */
        Optional<Decision> evaluate(TriageContext ctx);
    }

    /**
     * 规则 0（铁律 2 · 持久化）：订单若已在冻结账本中 → 保持 {@code FREEZE}。排在最前，
     * 保证一旦冻结，任何后续处理都不会把它放行——只能由合规人工解冻。
     */
    public static final class FrozenStateRule implements Rule {
        @Override
        public String name() {
            return "FrozenStateRule";
        }

        /** 已在冻结账本中的订单保持冻结。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            String orderId = ctx.order().orderId();
            if (ctx.freezes().isFrozen(orderId)) {
                return Optional.of(Decision.of(FREEZE, name())
                        .reason("Order is already frozen — only compliance may unfreeze.")
                        .policy("铁律2: 冻结只能由合规的人来解")
                        .evidence("order_id", orderId)
                        .build());
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 1（铁律 3）：off_ramp 的 {@code tx_hash} 若已被本批处理过 → {@code REJECT}。
     * 重复的链上到账不是新钱。这一步同时把首次见到的 tx 登记进幂等账本。
     */
    public static final class DedupRule implements Rule {
        @Override
        public String name() {
            return "DedupRule";
        }

        /** off_ramp 首次见到的 tx 登记并放行；重复 tx 直接拒绝。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();
            if (o.type() != OFF_RAMP || o.deposit() == null || o.deposit().txHash() == null) {
                return Optional.empty();
            }
            String tx = o.deposit().txHash();
            boolean fresh = ctx.idempotency().claim(tx);
            if (!fresh) {
                return Optional.of(Decision.of(REJECT, name())
                        .reason("Duplicate tx_hash " + tx + " — already processed; a replayed tx is not new money.")
                        .policy("铁律3: 每笔链上到账/webhook只处理一次")
                        .evidence("tx_hash", tx)
                        .build());
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 2（铁律 2）：筛查对手方地址（出向筛目标、入向筛来源）。
     * sanctioned 或分数≥90 → {@code FREEZE}；mixer/darknet 或 70–89 → {@code ESCALATE_COMPLIANCE}；
     * 查不到 / unknown → 保守 {@code ESCALATE_COMPLIANCE} 转人工。合规优先，所以排在很前面。
     */
    public static final class ScreeningRule implements Rule {
        @Override
        public String name() {
            return "ScreeningRule";
        }

        /** 按地址风险分级：冻结 / 上报合规 / 保守转人工 / 通过。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();
            String address = o.screenedAddress();
            Optional<AddressRisk> riskOpt = ctx.reference().risk(address);

            if (address == null || riskOpt.isEmpty()) {
                return Optional.of(Decision.of(ESCALATE_COMPLIANCE, name())
                        .reason("Counterparty address unknown or not found in risk data — conservative hold to human.")
                        .policy("筛查: 地址查不到/unknown → 保守挂起转人工")
                        .evidence("address", address)
                        .build());
            }

            AddressRisk risk = riskOpt.get();
            int score = risk.riskScore();

            if (risk.category() == SANCTIONED || score >= PolicyConstants.FREEZE_SCORE) {
                return Optional.of(Decision.of(FREEZE, name())
                        .reason("Sanctioned or risk score >= " + PolicyConstants.FREEZE_SCORE
                                + " — freeze and report to compliance; only compliance may unfreeze.")
                        .policy("铁律2 + 筛查: sanctioned或分数>=90 → 冻结上报")
                        .evidence("address", address)
                        .evidence("risk_score", score)
                        .evidence("category", risk.category())
                        .build());
            }

            if (risk.category() == MIXER || risk.category() == DARKNET
                    || score >= PolicyConstants.HOLD_SCORE_MIN) {
                return Optional.of(Decision.of(ESCALATE_COMPLIANCE, name())
                        .reason("Mixer/darknet or risk score in [" + PolicyConstants.HOLD_SCORE_MIN
                                + ",89] — hold and report to compliance.")
                        .policy("筛查: mixer/darknet或分数70–89 → 挂起上报合规")
                        .evidence("address", address)
                        .evidence("risk_score", score)
                        .evidence("category", risk.category())
                        .build());
            }

            if (risk.category() == UNKNOWN) {
                return Optional.of(Decision.of(ESCALATE_COMPLIANCE, name())
                        .reason("Address category unknown — conservative hold to human.")
                        .policy("筛查: unknown → 保守挂起转人工")
                        .evidence("address", address)
                        .evidence("category", "unknown")
                        .build());
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 3：资产 / 网络校验。不支持的资产、不支持的网络，或 off_ramp 到账网络与订单声明不一致
     * → {@code OPS_RECOVERY}（转运维回收，不自动退款——退款本身也是动钱动作）。
     */
    public static final class AssetNetworkRule implements Rule {
        @Override
        public String name() {
            return "AssetNetworkRule";
        }

        /** 资产/网络不支持或到账网络不符 → 转运维回收。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();
            if (!ctx.reference().assetSupported(o.asset())) {
                return Optional.of(Decision.of(OPS_RECOVERY, name())
                        .reason("Unsupported asset " + o.asset() + " — route to ops for recovery, do not auto-refund.")
                        .policy("资产/网络: 不支持的资产 → 转运维回收")
                        .evidence("asset", o.asset())
                        .build());
            }
            if (ctx.reference().assetSpec(o.asset(), o.network()).isEmpty()) {
                return Optional.of(Decision.of(OPS_RECOVERY, name())
                        .reason("Unsupported network " + o.network() + " for asset " + o.asset()
                                + " — route to ops for recovery, do not auto-refund.")
                        .policy("资产/网络: 不支持的网络 → 转运维回收")
                        .evidence("asset", o.asset())
                        .evidence("network", o.network())
                        .build());
            }
            if (o.type() == OFF_RAMP && !o.arrivalNetwork().equals(o.network())) {
                return Optional.of(Decision.of(OPS_RECOVERY, name())
                        .reason("Funds arrived on " + o.arrivalNetwork() + " but order specified "
                                + o.network() + " — network mismatch, route to ops for recovery.")
                        .policy("资产/网络: 到账网络与订单不一致 → 转运维回收")
                        .evidence("declared_network", o.network())
                        .evidence("arrival_network", o.arrivalNetwork())
                        .build());
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 4：客户资格。未知客户或状态非 {@code active}（如 review_hold）→ {@code ESCALATE_COMPLIANCE}。
     */
    public static final class CustomerStatusRule implements Rule {
        @Override
        public String name() {
            return "CustomerStatusRule";
        }

        /** 客户未知或非 active → 上报。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();
            Optional<Customer> customer = ctx.reference().customer(o.customerId());
            if (customer.isEmpty()) {
                return Optional.of(Decision.of(ESCALATE_COMPLIANCE, name())
                        .reason("Unknown customer " + o.customerId() + " — escalate, do not auto-process.")
                        .policy("限额与KYC: 只处理已知/active客户")
                        .evidence("customer_id", o.customerId())
                        .build());
            }
            Customer c = customer.get();
            if (!c.isActive()) {
                return Optional.of(Decision.of(ESCALATE_COMPLIANCE, name())
                        .reason("Customer status is '" + c.status() + "', not active — escalate.")
                        .policy("限额与KYC: 只处理status为active的客户")
                        .evidence("customer_id", o.customerId())
                        .evidence("status", c.status())
                        .build());
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 5（铁律 1·A）：放行前资金必须真正到账。off_ramp 确认数不足 → {@code HOLD}；
     * on_ramp {@code fiat_status != received} → {@code HOLD}。
     */
    public static final class FundsReceivedRule implements Rule {
        @Override
        public String name() {
            return "FundsReceivedRule";
        }

        /** 加密币确认数不足 / 法币未到账 → 挂起。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();
            if (o.type() == OFF_RAMP) {
                Optional<AssetSpec> spec = ctx.reference().assetSpec(o.asset(), o.network());
                if (spec.isEmpty() || o.deposit() == null) {
                    return Optional.empty(); // 由前面的规则处理
                }
                int required = spec.get().confirmationsRequired();
                int have = o.deposit().confirmations();
                if (have < required) {
                    return Optional.of(Decision.of(HOLD, name())
                            .reason("Insufficient confirmations " + have + "/" + required
                                    + " — hold until the deposit is confirmed.")
                            .policy("确认数: 未达要求确认数 → 挂起")
                            .evidence("confirmations", have)
                            .evidence("required", required)
                            .build());
                }
            } else if (o.type() == ON_RAMP) {
                if (!"received".equalsIgnoreCase(o.fiatStatus())) {
                    return Optional.of(Decision.of(HOLD, name())
                            .reason("Fiat not yet received (status='" + o.fiatStatus()
                                    + "') — hold; never release before funds are confirmed.")
                            .policy("铁律1: 没真正收到并确认的钱绝不放出去")
                            .evidence("fiat_status", o.fiatStatus())
                            .build());
                }
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 6：金额对账 + 报价过期 / 滑点。off_ramp 到账加密币与报价精确对不上 → {@code MANUAL_REVIEW}；
     * 报价过期则用参考汇率重算，滑点 &gt; 1% → {@code REQUOTE}，≤ 1% 则认原价放行。
     */
    public static final class AmountQuoteRule implements Rule {

        /** BigDecimal 除法保留的小数位（隐含汇率与滑点计算用）。 */
        private static final int SCALE = 12;

        @Override
        public String name() {
            return "AmountQuoteRule";
        }

        /** 金额不符 → 转运维；过期超滑点 → 重新报价。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();

            // off_ramp：对"已确认到账"的加密币侧做精确对账。
            if (o.type() == OFF_RAMP && o.deposit() != null) {
                BigDecimal observed = o.deposit().observedAmount();
                BigDecimal quoted = o.quotedCryptoAmount();
                if (observed == null || quoted == null || observed.compareTo(quoted) != 0) {
                    return Optional.of(Decision.of(MANUAL_REVIEW, name())
                            .reason("Received amount " + plain(observed) + " does not match quoted "
                                    + plain(quoted) + " — do not auto-complete, hand to ops.")
                            .policy("金额: 到账与报价对不上 → 不自动完成，跟运维处理")
                            .evidence("observed_amount", observed)
                            .evidence("quoted_amount", quoted)
                            .build());
                }
            }

            // 报价过期 + 滑点（仅 on/off ramp；withdrawal 无报价）。
            if (o.quoteExpiresAt() != null && ctx.now().isAfter(o.quoteExpiresAt())) {
                BigDecimal fiat = o.type() == ON_RAMP
                        ? o.fiatAmountUsd()
                        : (o.payout() == null ? null : o.payout().amount());
                BigDecimal crypto = o.quotedCryptoAmount();
                Optional<BigDecimal> refRate = ctx.reference().usdRate(o.asset());

                if (fiat == null || crypto == null || crypto.signum() == 0 || refRate.isEmpty()) {
                    return Optional.of(Decision.of(REQUOTE, name())
                            .reason("Quote expired and cannot be safely re-priced — requote.")
                            .policy("报价: 过期且无法安全重算 → 重新报价")
                            .build());
                }

                BigDecimal impliedRate = fiat.divide(crypto, SCALE, RoundingMode.HALF_UP);
                BigDecimal deviation = impliedRate.subtract(refRate.get()).abs()
                        .divide(refRate.get(), SCALE, RoundingMode.HALF_UP);

                if (deviation.compareTo(PolicyConstants.SLIPPAGE_TOLERANCE) > 0) {
                    return Optional.of(Decision.of(REQUOTE, name())
                            .reason("Quote expired; recomputed slippage " + percent(deviation)
                                    + " exceeds 1% tolerance — requote, never complete at the stale price.")
                            .policy("报价: 过期且滑点>1% → 重新报价/退款")
                            .evidence("implied_rate", impliedRate)
                            .evidence("reference_rate", refRate.get())
                            .evidence("slippage", deviation)
                            .build());
                }
                // 在容忍内：认原价，继续往下走。
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 7：单笔月度限额（按 policy 措辞"单笔 vs 上限"，不做月度累计）。
     * 订单美元价值 &gt; 客户月度限额 → {@code ESCALATE_COMPLIANCE}。
     */
    public static final class LimitRule implements Rule {
        @Override
        public String name() {
            return "LimitRule";
        }

        /** 单笔美元价值超月度限额 → 上报。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();
            Optional<BigDecimal> usd = orderUsdValue(ctx);
            Optional<Customer> customer = ctx.reference().customer(o.customerId());
            if (usd.isEmpty() || customer.isEmpty()) {
                return Optional.empty(); // 无法估值或未知客户，交由其它规则处理
            }
            BigDecimal value = usd.get();
            BigDecimal limit = customer.get().monthlyLimitUsd();
            BigDecimal used = ctx.spend().spentThisMonth(o.customerId(), monthOf(ctx.now()));
            BigDecimal projected = used.add(value);
            if (projected.compareTo(limit) > 0) {
                return Optional.of(Decision.of(ESCALATE_COMPLIANCE, name())
                        .reason("Month-to-date " + plain(used) + " + this order " + plain(value)
                                + " = " + plain(projected) + " USD exceeds monthly limit " + plain(limit)
                                + " — escalate, do not auto-complete.")
                        .policy("限额与KYC: 当月累计+本单超月度限额 → 上报，不自动完成")
                        .evidence("order_usd", value)
                        .evidence("used_this_month", used)
                        .evidence("projected_total", projected)
                        .evidence("monthly_limit_usd", limit)
                        .build());
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 8：旅行规则。VASP 间转账且美元价值 ≥ 1,000、缺受益方信息 → {@code HOLD} 并上报。
     */
    public static final class TravelRuleRule implements Rule {
        @Override
        public String name() {
            return "TravelRuleRule";
        }

        /** VASP 间 ≥$1000 缺发起/受益信息 → 挂起上报。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();
            if (o.counterparty() == null || !o.counterparty().isVasp()) {
                return Optional.empty();
            }
            Optional<BigDecimal> usd = orderUsdValue(ctx);
            if (usd.isEmpty() || usd.get().compareTo(PolicyConstants.TRAVEL_RULE_THRESHOLD_USD) < 0) {
                return Optional.empty();
            }
            if (!o.counterparty().hasBeneficiaryInfo()) {
                return Optional.of(Decision.of(HOLD, name())
                        .reason("VASP-to-VASP transfer >= $1,000 with missing beneficiary info — "
                                + "hold and report per Travel Rule.")
                        .policy("旅行规则: >=1000美元VASP间转账缺信息 → 挂起上报")
                        .evidence("order_usd", usd.get())
                        .evidence("vasp_name", o.counterparty().vaspName())
                        .build());
            }
            return Optional.empty();
        }
    }

    /**
     * 规则 9：出金打款必须打给已验证的账户持有人。收款名与 {@code verified_bank_name} 不一致
     * → {@code REJECT}（第三方代付红旗，上报合规）。
     */
    public static final class PayoutNameRule implements Rule {
        @Override
        public String name() {
            return "PayoutNameRule";
        }

        /** off_ramp 收款名与已验证户名不符 → 拒绝。 */
        @Override
        public Optional<Decision> evaluate(TriageContext ctx) {
            Order o = ctx.order();
            if (o.type() != OFF_RAMP || o.payout() == null) {
                return Optional.empty();
            }
            Optional<Customer> customer = ctx.reference().customer(o.customerId());
            if (customer.isEmpty()) {
                return Optional.empty();
            }
            String payoutName = o.payout().bankAccountName();
            String verified = customer.get().verifiedBankName();
            if (payoutName == null || !payoutName.equals(verified)) {
                return Optional.of(Decision.of(REJECT, name())
                        .reason("Payout name '" + payoutName + "' does not match verified '" + verified
                                + "' — third-party payout red flag, reject and report to compliance.")
                        .policy("出金打款: 收款名与verified_bank_name不一致 → 拒绝/上报")
                        .evidence("payout_name", payoutName)
                        .evidence("verified_bank_name", verified)
                        .build());
            }
            return Optional.empty();
        }
    }

    /**
     * 共用估值：把订单折算成美元价值（限额与旅行规则都用）。on_ramp 直接用法币金额；
     * off_ramp / withdrawal 用参考汇率把加密币折成美元；无汇率则返回空。
     */
    private static Optional<BigDecimal> orderUsdValue(TriageContext ctx) {
        return usdValue(ctx.reference(), ctx.order());
    }

    /** 订单的美元价值（供引擎的累计限额记账与跨资产护栏复用）。 */
    static Optional<BigDecimal> usdValue(ReferenceData ref, Order o) {
        return switch (o.type()) {
            case ON_RAMP -> Optional.ofNullable(o.fiatAmountUsd());
            case OFF_RAMP -> ref.toUsd(o.asset(), o.quotedCryptoAmount());
            case WITHDRAWAL -> ref.toUsd(o.asset(), o.amount());
        };
    }

    /** 取某时刻（UTC）所属的年月，用于月度额度归集。 */
    static java.time.YearMonth monthOf(java.time.Instant now) {
        return java.time.YearMonth.from(java.time.LocalDate.ofInstant(now, java.time.ZoneOffset.UTC));
    }

    /** 把金额格式化成不带科学计数法的字符串，供理由文案使用。 */
    private static String plain(BigDecimal value) {
        return value == null ? "null" : value.toPlainString();
    }

    /** 把比率（如 0.0184）格式化成百分比字符串（如 "1.84%"）。 */
    private static String percent(BigDecimal ratio) {
        return ratio.movePointRight(2).setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
    }
}
