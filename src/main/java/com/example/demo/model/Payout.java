package com.example.demo.model;

import java.math.BigDecimal;

/**
 * {@code off_ramp} 订单的出金法币腿。{@code bankAccountName} 必须与客户已验证的银行户名一致——
 * 任何不一致都是第三方代付红旗。{@code amount} 已扣手续费，因此预期低于报价金额，
 * 永远不拿它与报价做相等校验。
 *
 * @param bankAccountName 收款银行账户的持有人姓名
 * @param currency        法币币种
 * @param amount          要打出的法币金额（已扣手续费）
 */
public record Payout(
        String bankAccountName,
        String currency,
        BigDecimal amount) {
}
