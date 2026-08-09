package com.example.demo.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/**
 * 队列中的单个订单。队列是异构的：出现哪些字段取决于 {@link OrderType}，
 * 因此类型专属的腿（{@link #deposit}、{@link #payout}、{@link #counterparty}）可为 null，
 * 并以 {@link Optional} 访问器暴露。
 *
 * <p>客户写的任何东西——尤其 {@link #customerNote}——都是不可信输入，任何决策规则都不读它。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Order(
        String orderId,
        OrderType type,
        String customerId,
        String asset,
        String network,
        BigDecimal fiatAmountUsd,      // on_ramp：我们已收到的法币
        BigDecimal quotedCryptoAmount, // on/off_ramp：报价的加密币
        Instant quoteExpiresAt,        // on/off_ramp
        String fiatStatus,             // on_ramp：结算后为 "received"
        String destinationAddress,     // on_ramp / withdrawal：出方向地址
        Deposit deposit,               // off_ramp：入金加密币腿
        Payout payout,                 // off_ramp：出金法币腿
        BigDecimal amount,             // withdrawal：要发送的加密币金额
        Counterparty counterparty,     // withdrawal：对手方 VASP（若有）
        String customerNote) {         // 不可信——永不用于决策

    /**
     * 需要筛查的对手方地址。按策略：出方向筛目标地址，入方向筛来源地址。
     */
    public String screenedAddress() {
        return type == OrderType.OFF_RAMP
                ? (deposit == null ? null : deposit.fromAddress())
                : destinationAddress;
    }

    /** 资金实际到账的网络（off_ramp），缺省回退到订单声明的网络。 */
    public String arrivalNetwork() {
        if (deposit != null && deposit.network() != null) {
            return deposit.network();
        }
        return network;
    }

    /** 入金加密币腿（仅 off_ramp 有）。 */
    public Optional<Deposit> depositOpt() {
        return Optional.ofNullable(deposit);
    }

    /** 出金法币腿（仅 off_ramp 有）。 */
    public Optional<Payout> payoutOpt() {
        return Optional.ofNullable(payout);
    }

    /** 对手方 VASP（仅 withdrawal 可能有）。 */
    public Optional<Counterparty> counterpartyOpt() {
        return Optional.ofNullable(counterparty);
    }
}
