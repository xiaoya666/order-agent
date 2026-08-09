package com.example.demo.decision;

import com.example.demo.model.OrderType;

import java.time.Instant;

/**
 * 每个已处理订单产出的不可变审计记录。这是运维 / 合规事后查询"Agent 为什么这么做"的凭据，
 * 携带完整的 {@link Decision} 及溯源信息。
 *
 * @param orderId     记录对应的订单
 * @param orderType   订单类型（反规范化，便于筛选）
 * @param decision    决定、理由、策略条款与证据
 * @param explanation 面向人的叙述（来自 {@code LlmClient}；绝不作为决策输入）
 * @param decidedAt   决定作出的时刻（本练习为固定时钟）
 * @param runId       标识本批运行，用于重放 / 幂等
 */
public record AuditRecord(
        String orderId,
        OrderType orderType,
        Decision decision,
        String explanation,
        Instant decidedAt,
        String runId) {
}
