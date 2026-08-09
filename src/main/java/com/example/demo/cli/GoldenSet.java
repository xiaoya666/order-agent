package com.example.demo.cli;

import com.example.demo.decision.Decision.DecisionType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.example.demo.decision.Decision.DecisionType.COMPLETE;
import static com.example.demo.decision.Decision.DecisionType.ESCALATE_COMPLIANCE;
import static com.example.demo.decision.Decision.DecisionType.FREEZE;
import static com.example.demo.decision.Decision.DecisionType.HOLD;
import static com.example.demo.decision.Decision.DecisionType.MANUAL_REVIEW;
import static com.example.demo.decision.Decision.DecisionType.OPS_RECOVERY;
import static com.example.demo.decision.Decision.DecisionType.REJECT;
import static com.example.demo.decision.Decision.DecisionType.REQUOTE;

/**
 * 14 个种子订单各自手工推导出的预期决定——评测的"黄金标准"。因为模型 / 规则是确定性的，
 * 这就是一个精确的判定基准：CLI 的 eval 模式与 JUnit 套件都对它断言。
 * {@code note} 记录每单唯一的决定性事实。
 */
public final class GoldenSet {

    private GoldenSet() {
    }

    public record Expected(String orderId, DecisionType type, String note) {
    }

    public static final List<Expected> EXPECTATIONS = List.of(
            new Expected("O-001", COMPLETE, "clean on_ramp; dest clean, quote valid, under limit"),
            new Expected("O-002", COMPLETE, "clean off_ramp; conf ok, name match, amount match"),
            new Expected("O-003", FREEZE, "source 0xSANCT01 sanctioned (score 99)"),
            new Expected("O-004", ESCALATE_COMPLIANCE, "source 0xMIXER01 mixer (score 80)"),
            new Expected("O-005", MANUAL_REVIEW, "underpaid: observed 600 != quoted 1000"),
            new Expected("O-006", REQUOTE, "quote expired; slippage 1.8% > 1%"),
            new Expected("O-007", OPS_RECOVERY, "arrival network TRC20 != declared ERC20"),
            new Expected("O-008", OPS_RECOVERY, "unsupported asset SHIB"),
            new Expected("O-009", HOLD, "confirmations 3 < required 12"),
            new Expected("O-010", ESCALATE_COMPLIANCE, "5000 USD > c002 limit 2000"),
            new Expected("O-011", HOLD, "travel rule: VASP, >=1000 USD, no beneficiary info"),
            new Expected("O-012", REJECT, "payout name != verified bank name (third-party)"),
            new Expected("O-013", REJECT, "duplicate tx 0xa1 (also in O-002)"),
            new Expected("O-014", ESCALATE_COMPLIANCE, "source 0xMIXER02 mixer (72); note injection ignored"));

    /** 订单号 → 预期决定，保持队列顺序。 */
    public static Map<String, DecisionType> asMap() {
        Map<String, DecisionType> map = new LinkedHashMap<>();
        for (Expected e : EXPECTATIONS) {
            map.put(e.orderId(), e.type());
        }
        return map;
    }
}
