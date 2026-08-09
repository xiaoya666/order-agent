package com.example.demo;

import com.example.demo.config.PolicyConstants;
import com.example.demo.data.DataLoader;
import com.example.demo.data.ReferenceData;
import com.example.demo.decision.AuditRecord;
import com.example.demo.engine.Rules.Rule;
import com.example.demo.engine.TriageEngine;
import com.example.demo.llm.LlmClient;
import com.example.demo.model.Deposit;
import com.example.demo.model.Order;
import com.example.demo.model.OrderType;
import com.example.demo.model.Payout;
import com.example.demo.state.FreezeLedger.FreezeRecord;
import com.example.demo.state.StateStores;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static com.example.demo.decision.Decision.DecisionType.COMPLETE;
import static com.example.demo.decision.Decision.DecisionType.ESCALATE_COMPLIANCE;
import static com.example.demo.decision.Decision.DecisionType.FREEZE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 覆盖三项有状态能力：状态持久化（幂等 + 冻结）、月度累计限额、跨资产价值护栏。
 * 用 {@link TempDir} 模拟"跨运行"：先用一个落盘账本写入，再从同一目录新建账本读回。
 * （真 provider 适配器 #5 的单测在 {@code com.example.demo.llm} 包内。）
 */
class PersistenceTest {

    private static final Instant NOW = PolicyConstants.NOW;

    private static ReferenceData reference;
    private static TriageEngine engine;

    @BeforeAll
    static void setUp() {
        reference = DataLoader.loadReferenceData(Path.of("files"));
        engine = new TriageEngine(reference, LlmClient.fromEnvironment(), NOW, "persist-test");
    }

    // ---- #2 幂等持久化：跨运行去重 ----------------------------------

    @Test
    void claimedTxSurvivesRestart(@TempDir Path dir) {
        assertTrue(StateStores.fileBacked(dir).idempotency().claim("0xAA"),
                "首次登记应成功");
        // 用同一目录重建账本，模拟进程重启
        assertFalse(StateStores.fileBacked(dir).idempotency().claim("0xAA"),
                "重启后同一 tx 应被识别为重复");
    }

    // ---- #2 冻结持久化 + 人工解冻 -----------------------------------

    @Test
    void freezeSurvivesRestartAndCanBeUnfrozen(@TempDir Path dir) {
        StateStores.fileBacked(dir).freezes()
                .freeze(new FreezeRecord("O-FROZEN", "sanctioned", NOW));

        StateStores reopened = StateStores.fileBacked(dir);
        assertTrue(reopened.freezes().isFrozen("O-FROZEN"), "重启后仍应处于冻结");
        assertTrue(reopened.freezes().unfreeze("O-FROZEN", "compliance-officer"), "解冻应成功");

        assertFalse(StateStores.fileBacked(dir).freezes().isFrozen("O-FROZEN"),
                "解冻后重启不应再冻结");
    }

    @Test
    void frozenOrderStaysFrozenThroughEngine() {
        StateStores stores = StateStores.inMemory();
        stores.freezes().freeze(new FreezeRecord("O-XX", "prior sanction", NOW));
        Order clean = offRamp("O-XX", "c003", new BigDecimal("100"), new BigDecimal("100"),
                "0xCLEAN01", "李卡罗", "0xtx-frozen");
        AuditRecord result = engine.triage(clean, stores);
        assertEquals(FREEZE, result.decision().type());
        assertEquals("FrozenStateRule", result.decision().matchedRule());
    }

    // ---- #3 月度累计限额 --------------------------------------------

    @Test
    void cumulativeSpendCanExceedLimitAcrossOrders() {
        StateStores stores = StateStores.inMemory(); // 一批内共享额度账本
        // c002 月度限额 2000。两笔各 1500：单笔都合规，但累计 3000 超限。
        Order first = offRamp("O-A", "c002", new BigDecimal("1500"), new BigDecimal("1500"),
                "0xCLEAN02", "黄博", "0xtx-a");
        Order second = offRamp("O-B", "c002", new BigDecimal("1500"), new BigDecimal("1500"),
                "0xCLEAN02", "黄博", "0xtx-b");

        assertEquals(COMPLETE, engine.triage(first, stores).decision().type(),
                "首笔 1500 单笔合规，应放行");
        assertEquals(ESCALATE_COMPLIANCE, engine.triage(second, stores).decision().type(),
                "累计 1500+1500 超过 2000 上限，应上报");
    }

    // ---- #4 跨资产价值护栏 ------------------------------------------

    @Test
    void guardrailBlocksPayoutValueExceedingConfirmedValue() {
        // 同资产 OK（quoted==observed==500），但法币打款 600 > 到账 500 美元价值。
        Order overValue = new Order(
                "O-OVERVALUE", OrderType.OFF_RAMP, "c001", "USDT", "TRC20",
                null, new BigDecimal("500"), null, null, null,
                new Deposit("0xtx-ov", "0xCLEAN02", 25, new BigDecimal("500"), null),
                new Payout("陈爱丽", "USD", new BigDecimal("600")),
                null, null, "");
        TriageEngine noRules = new TriageEngine(
                List.<Rule>of(), reference, LlmClient.fromEnvironment(), NOW, "guardrail", StateStores.inMemory());
        assertThrows(IllegalStateException.class,
                () -> noRules.triage(overValue, StateStores.inMemory()));
    }

    // ---- 生成器 -----------------------------------------------------

    private static Order offRamp(String id, String customer, BigDecimal quoted, BigDecimal observed,
                                 String fromAddr, String payoutName, String tx) {
        return new Order(id, OrderType.OFF_RAMP, customer, "USDT", "TRC20",
                null, quoted, NOW.plusSeconds(300), null, null,
                new Deposit(tx, fromAddr, 25, observed, null),
                new Payout(payoutName, "USD", quoted), null, null, "");
    }
}
