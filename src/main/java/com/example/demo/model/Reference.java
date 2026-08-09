package com.example.demo.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * 权威参考数据的值对象，集中放在这里，因为它们是系统里可信的"事实来源"一侧
 * （与不可信的订单输入相对）。规则读取它们，绝不推断其中没有的信息。
 */
public final class Reference {

    private Reference() {
    }

    /**
     * 一个已 KYC 的客户。本练习中 {@code monthlyLimitUsd} 按单笔上限用
     * （策略写"单笔不能超过...月度限额"）；必须为 {@code active} 才能自动处理。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Customer(
            String name,
            int kycTier,
            BigDecimal monthlyLimitUsd,
            String verifiedBankName,
            String status) {

        /** 是否为可自动处理的 active 状态。 */
        public boolean isActive() {
            return "active".equalsIgnoreCase(status);
        }
    }

    /** 每个 asset+network 的结算参数。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AssetSpec(
            BigDecimal minAmount,
            int confirmationsRequired) {
    }

    /** 单个地址的链上分析（stub）结果。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AddressRisk(
            int riskScore,
            RiskCategory category) {
    }

    /** 链上分析风险类别。任何无法识别的值都归为 {@link #UNKNOWN}。 */
    public enum RiskCategory {
        CLEAN,
        MIXER,
        DARKNET,
        SANCTIONED,
        UNKNOWN;

        /** 从 JSON 字符串解析类别；null 或无法识别都归为 {@link #UNKNOWN}。 */
        @JsonCreator
        public static RiskCategory fromWire(String value) {
            if (value == null) {
                return UNKNOWN;
            }
            for (RiskCategory c : values()) {
                if (c.name().equalsIgnoreCase(value)) {
                    return c;
                }
            }
            return UNKNOWN;
        }
    }
}
