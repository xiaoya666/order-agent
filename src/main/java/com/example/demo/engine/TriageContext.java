package com.example.demo.engine;

import com.example.demo.data.ReferenceData;
import com.example.demo.model.Order;
import com.example.demo.state.FreezeLedger;
import com.example.demo.state.IdempotencyStore;
import com.example.demo.state.SpendLedger;
import com.example.demo.state.StateStores;

import java.time.Instant;

/**
 * 传给每条规则的只读上下文：待评估订单、可信参考数据、固定评估时刻，以及本批共享的有状态账本
 * （幂等 / 冻结 / 月度额度）。把这些打包在一起让规则签名统一，这正是规则链能把规则当成可互换
 * 单元处理的前提。
 */
public final class TriageContext {

    private final Order order;
    private final ReferenceData reference;
    private final Instant now;
    private final StateStores stores;

    public TriageContext(Order order, ReferenceData reference, Instant now, StateStores stores) {
        this.order = order;
        this.reference = reference;
        this.now = now;
        this.stores = stores;
    }

    /** 待分诊的订单。 */
    public Order order() {
        return order;
    }

    /** 可信参考数据（客户 / 资产 / 地址风险 / 汇率）。 */
    public ReferenceData reference() {
        return reference;
    }

    /** 评估用的固定"现在"（用于报价过期判断）。 */
    public Instant now() {
        return now;
    }

    /** tx 去重账本（铁律 3）。 */
    public IdempotencyStore idempotency() {
        return stores.idempotency();
    }

    /** 冻结账本（铁律 2）。 */
    public FreezeLedger freezes() {
        return stores.freezes();
    }

    /** 月度已用额度账本（累计限额）。 */
    public SpendLedger spend() {
        return stores.spend();
    }
}
