package com.example.demo.state;

import java.nio.file.Path;

/**
 * 把分诊运行需要的三个有状态账本打包在一起，作为一个参数传给引擎：
 * 幂等（去重）、冻结、月度额度。提供两种装配：
 * <ul>
 *   <li>{@link #inMemory()} —— 纯内存，确定、无副作用，评测与单批处理用；</li>
 *   <li>{@link #fileBacked(Path)} —— 幂等与冻结落盘，重启 / 跨批次仍成立（月度额度真实系统接外部流水）。</li>
 * </ul>
 *
 * @param idempotency tx 去重账本
 * @param freezes     冻结账本
 * @param spend       月度已用额度账本
 */
public record StateStores(IdempotencyStore idempotency, FreezeLedger freezes, SpendLedger spend) {

    /** 全内存装配。 */
    public static StateStores inMemory() {
        return new StateStores(
                new InMemoryIdempotencyStore(),
                new InMemoryFreezeLedger(),
                new InMemorySpendLedger());
    }

    /** 幂等 + 冻结落盘到 {@code dir}；月度额度仍用内存（真实系统接外部流水库）。 */
    public static StateStores fileBacked(Path dir) {
        return new StateStores(
                new FileIdempotencyStore(dir.resolve("seen-tx.log")),
                new FileFreezeLedger(dir.resolve("freezes.json")),
                new InMemorySpendLedger());
    }
}
