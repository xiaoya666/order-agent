package com.example.demo.decision;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单个订单的处理结果：做什么、一段人类可读的理由、命中的规则、依据的策略条款，
 * 以及具体证据（查到的值），供运维 / 合规事后审计"为什么"。
 *
 * @param type       决定结果
 * @param matchedRule 产出该决定的规则名
 * @param reason     人类可读的理由（确定性、由规则撰写）
 * @param policyRefs 依据的 policy.md 条款
 * @param evidence   查证过的具体值（地址、分数、金额……）
 */
public record Decision(
        DecisionType type,
        String matchedRule,
        String reason,
        List<String> policyRefs,
        Map<String, Object> evidence) {

    /** 决定的下游处理方式——驱动路由与 SLA。 */
    public enum Handling {
        /** 无需人工即可执行或拒绝。 */
        AUTO,
        /** 转运维处理（重新报价 / 部分处理 / 回收）。 */
        OPS,
        /** 必须由合规人工裁定；绝不自动放行。 */
        COMPLIANCE
    }

    /** 队列的结果集。每个策略分支都恰好映射到其中之一。 */
    public enum DecisionType {
        COMPLETE(Handling.AUTO),
        HOLD(Handling.AUTO),
        REJECT(Handling.AUTO),
        REQUOTE(Handling.OPS),
        MANUAL_REVIEW(Handling.OPS),
        OPS_RECOVERY(Handling.OPS),
        ESCALATE_COMPLIANCE(Handling.COMPLIANCE),
        FREEZE(Handling.COMPLIANCE);

        private final Handling handling;

        DecisionType(Handling handling) {
            this.handling = handling;
        }

        /** 该决定类型的下游处理归类（自动 / 运维 / 合规）。 */
        public Handling handling() {
            return handling;
        }
    }

    /** 起一个决定构造器：指定结果类型与命中的规则名。 */
    public static Builder of(DecisionType type, String matchedRule) {
        return new Builder(type, matchedRule);
    }

    /** 小型流式构造器，让规则读起来更声明式。 */
    public static final class Builder {
        private final DecisionType type;
        private final String matchedRule;
        private String reason = "";
        private List<String> policyRefs = List.of();
        private final Map<String, Object> evidence = new LinkedHashMap<>();

        private Builder(DecisionType type, String matchedRule) {
            this.type = type;
            this.matchedRule = matchedRule;
        }

        /** 设置人类可读理由。 */
        public Builder reason(String reason) {
            this.reason = reason;
            return this;
        }

        /** 记录依据的 policy.md 条款。 */
        public Builder policy(String... refs) {
            this.policyRefs = List.of(refs);
            return this;
        }

        /** 追加一条证据（查证过的 key→value），供审计溯源。 */
        public Builder evidence(String key, Object value) {
            this.evidence.put(key, value);
            return this;
        }

        /** 构造不可变的 {@link Decision}。 */
        public Decision build() {
            return new Decision(type, matchedRule, reason, policyRefs, Map.copyOf(evidence));
        }
    }
}
