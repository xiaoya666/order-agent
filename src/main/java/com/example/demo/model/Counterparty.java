package com.example.demo.model;

/**
 * {@code withdrawal} 的对手方。当对手方是另一家 VASP 且转账金额达到 1,000 美元等值及以上时，
 * 发送前需要旅行规则要求的发起方 / 受益方信息。
 *
 * @param isVasp          目标是否为另一家 VASP
 * @param vaspName        对手方 VASP 名称（可能是 "unknown"）
 * @param beneficiaryInfo 受益方信息载荷；null / 空白表示缺失
 */
public record Counterparty(
        boolean isVasp,
        String vaspName,
        Object beneficiaryInfo) {

    /** 只有受益方信息确实存在时，旅行规则才算满足。 */
    public boolean hasBeneficiaryInfo() {
        return beneficiaryInfo != null
                && !beneficiaryInfo.toString().isBlank();
    }
}
