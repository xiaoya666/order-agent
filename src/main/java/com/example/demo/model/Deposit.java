package com.example.demo.model;

import java.math.BigDecimal;

/**
 * {@code off_ramp} 订单的入金加密币腿：客户往我们这里的链上转账。
 * {@code network} 可能存在且与订单声明的网络不同——这种不一致属于运维回收，而非自动退款。
 *
 * @param txHash         链上交易哈希；幂等键（每笔只处理一次）
 * @param fromAddress    对手方来源地址（入方向筛查它）
 * @param confirmations  当前观测到的确认数
 * @param observedAmount 实际收到的加密币金额（"已确认到账"的权威数字）
 * @param network        资金实际到账的网络；null 表示"按声明"
 */
public record Deposit(
        String txHash,
        String fromAddress,
        int confirmations,
        BigDecimal observedAmount,
        String network) {
}
