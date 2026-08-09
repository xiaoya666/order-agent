package com.example.demo.model;

import com.fasterxml.jackson.annotation.JsonCreator;

/**
 * 异常队列里的三种订单类型。资金流动方向决定了哪些检查生效，所有规则都以此为分派依据。
 *
 * <ul>
 *   <li>{@link #ON_RAMP} 入金：客户付了法币，我们欠他加密币，要发到外部地址。</li>
 *   <li>{@link #OFF_RAMP} 出金：客户把加密币转给我们，我们欠他法币，要打到银行。</li>
 *   <li>{@link #WITHDRAWAL} 提币：客户把钱包里的加密币发到某个外部地址。</li>
 * </ul>
 */
public enum OrderType {
    ON_RAMP("on_ramp"),
    OFF_RAMP("off_ramp"),
    WITHDRAWAL("withdrawal");

    private final String wire;

    OrderType(String wire) {
        this.wire = wire;
    }

    /** 我们往外发币时为 {@code true}（此时筛查目标地址）。 */
    public boolean isOutboundCrypto() {
        return this == ON_RAMP || this == WITHDRAWAL;
    }

    /** 从 JSON 线上字符串（如 "on_ramp"）解析为枚举；未知值抛异常。 */
    @JsonCreator
    public static OrderType fromWire(String value) {
        for (OrderType t : values()) {
            if (t.wire.equals(value)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unknown order type: " + value);
    }
}
