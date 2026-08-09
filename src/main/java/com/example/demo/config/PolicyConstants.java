package com.example.demo.config;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 把策略阈值集中在一处，这样"下周改一条规则"就是改这里的常量，而不是在逻辑里到处找。
 * 这些对应 {@code policy.md} 里写明的数值旋钮。
 */
public final class PolicyConstants {

    private PolicyConstants() {
    }

    /** 策略把报价过期判断里的"现在"固定在这一刻。 */
    public static final Instant NOW = Instant.parse("2026-07-28T12:00:00Z");

    /** 达到或超过此风险分即冻结上报（绝不放行）。 */
    public static final int FREEZE_SCORE = 90;

    /** "挂起并上报合规"风险区间的下界。 */
    public static final int HOLD_SCORE_MIN = 70;

    /** 报价过期时按原价放行的滑点容忍度。 */
    public static final BigDecimal SLIPPAGE_TOLERANCE = new BigDecimal("0.01"); // 1%

    /** 旅行规则阈值：VASP 间转账达到该美元金额需附信息。 */
    public static final BigDecimal TRAVEL_RULE_THRESHOLD_USD = new BigDecimal("1000");
}
