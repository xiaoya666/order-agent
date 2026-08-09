package com.example.demo.state;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;

/**
 * 客户月度已用额度账本，用于把限额从"单笔 vs 上限"升级为"当月累计 + 本单 vs 上限"，
 * 防止拆单绕过限额。抽象成接口，是为了让真实系统接入外部月度流水；本练习提供内存实现，
 * 在一批内随放行累加。
 */
public interface SpendLedger {

    /** 该客户在给定月份已放行的美元总额（无记录则为 0）。 */
    BigDecimal spentThisMonth(String customerId, YearMonth month);

    /** 记一笔已放行的美元金额（在订单 {@code COMPLETE} 时调用）。 */
    void record(String customerId, YearMonth month, BigDecimal usd);
}

/** 纯内存实现：一批处理内累计；真实系统应改为读写外部流水库。 */
final class InMemorySpendLedger implements SpendLedger {

    private final Map<String, BigDecimal> used = new HashMap<>();

    private static String key(String customerId, YearMonth month) {
        return customerId + "|" + month;
    }

    @Override
    public BigDecimal spentThisMonth(String customerId, YearMonth month) {
        return used.getOrDefault(key(customerId, month), BigDecimal.ZERO);
    }

    @Override
    public void record(String customerId, YearMonth month, BigDecimal usd) {
        used.merge(key(customerId, month), usd, BigDecimal::add);
    }
}
