package com.example.demo.data;

import com.example.demo.model.Reference.AddressRisk;
import com.example.demo.model.Reference.AssetSpec;
import com.example.demo.model.Reference.Customer;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

/**
 * 权威参考数据的不可变内存视图。每次运行加载一次（数据量小、只读），随后被所有订单共享——
 * 这样逐单分诊零 I/O、成本极低，天生扛得住上万单。
 *
 * <p>凡"缺失有意义"的地方，访问器都返回 {@link Optional}：规则必须对"查不到"保守处理，
 * 而不是去推断缺失的信息。
 */
public final class ReferenceData {

    private final Map<String, Customer> customers;
    private final Map<String, Map<String, AssetSpec>> assets; // asset -> network -> spec
    private final Map<String, AddressRisk> addressRisk;
    private final Map<String, BigDecimal> rates;              // "BTC/USD" -> 价格

    public ReferenceData(Map<String, Customer> customers,
                         Map<String, Map<String, AssetSpec>> assets,
                         Map<String, AddressRisk> addressRisk,
                         Map<String, BigDecimal> rates) {
        this.customers = Map.copyOf(customers);
        this.assets = Map.copyOf(assets);
        this.addressRisk = Map.copyOf(addressRisk);
        this.rates = Map.copyOf(rates);
    }

    /** 按客户号查客户；查不到返回空。 */
    public Optional<Customer> customer(String id) {
        return Optional.ofNullable(customers.get(id));
    }

    /** 该资产是否受支持（存在于 assets.json）。 */
    public boolean assetSupported(String asset) {
        return assets.containsKey(asset);
    }

    /** 查某 asset+network 的结算参数（最小金额 / 所需确认数）；不支持则返回空。 */
    public Optional<AssetSpec> assetSpec(String asset, String network) {
        Map<String, AssetSpec> byNetwork = assets.get(asset);
        return byNetwork == null ? Optional.empty() : Optional.ofNullable(byNetwork.get(network));
    }

    /** 查地址的链上风险；地址为 null 或查不到则返回空（调用方须保守处理）。 */
    public Optional<AddressRisk> risk(String address) {
        return address == null ? Optional.empty() : Optional.ofNullable(addressRisk.get(address));
    }

    /** 一个加密币单位的美元中间价；没有该资产的汇率则返回空。 */
    public Optional<BigDecimal> usdRate(String asset) {
        return Optional.ofNullable(rates.get(asset + "/USD"));
    }

    /** 一笔加密币金额的美元价值；该资产无已知汇率则返回空。 */
    public Optional<BigDecimal> toUsd(String asset, BigDecimal cryptoAmount) {
        if (cryptoAmount == null) {
            return Optional.empty();
        }
        return usdRate(asset).map(cryptoAmount::multiply);
    }
}
