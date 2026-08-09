package com.example.demo.cli;

import com.example.demo.config.PolicyConstants;
import com.example.demo.data.DataLoader;
import com.example.demo.data.ReferenceData;
import com.example.demo.decision.AuditRecord;
import com.example.demo.decision.Decision.DecisionType;
import com.example.demo.engine.TriageEngine;
import com.example.demo.llm.LlmClient;
import com.example.demo.model.Order;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 命令行入口。两个子命令：
 * <ul>
 *   <li>{@code queue} —— 分诊每个订单，逐单打印审计记录。</li>
 *   <li>{@code eval}  —— 分诊后对 {@link GoldenSet} 基准断言。</li>
 * </ul>
 * 素材目录默认 {@code files}，可用第二个参数覆盖。
 */
public final class Main {

    private Main() {
    }

    /** 入口：加载素材、跑队列，再按子命令输出审计记录或跑评测。 */
    public static void main(String[] args) throws Exception {
        String command = args.length > 0 ? args[0] : "queue";
        Path dir = Path.of(args.length > 1 ? args[1] : "files");

        ReferenceData reference = DataLoader.loadReferenceData(dir);
        List<Order> orders = DataLoader.loadOrders(dir.resolve("orders.jsonl"));

        TriageEngine engine = new TriageEngine(
                reference, LlmClient.fromEnvironment(), PolicyConstants.NOW, "run-" + UUID.randomUUID());
        List<AuditRecord> records = engine.runQueue(orders);

        switch (command) {
            case "queue" -> runQueue(records);
            case "eval" -> System.exit(runEval(records));
            default -> {
                System.err.println("Unknown command: " + command + " (expected 'queue' or 'eval')");
                System.exit(2);
            }
        }
    }

    /** 逐单打印审计记录（美化 JSON），末尾附各决定类型的计数汇总。 */
    private static void runQueue(List<AuditRecord> records) throws Exception {
        var writer = DataLoader.mapper().writerWithDefaultPrettyPrinter();
        for (AuditRecord record : records) {
            System.out.println(writer.writeValueAsString(record));
        }
        printSummary(records);
    }

    /** 对黄金标准逐单断言，打印 PASS/FAIL；有不一致返回退出码 1。 */
    private static int runEval(List<AuditRecord> records) {
        Map<String, DecisionType> expected = GoldenSet.asMap();
        Map<String, DecisionType> actual = new LinkedHashMap<>();
        records.forEach(r -> actual.put(r.orderId(), r.decision().type()));

        int failures = 0;
        System.out.println("=== Golden-set eval (" + records.size() + " orders) ===");
        for (var entry : expected.entrySet()) {
            String id = entry.getKey();
            DecisionType want = entry.getValue();
            DecisionType got = actual.get(id);
            boolean ok = want == got;
            if (!ok) {
                failures++;
            }
            System.out.printf("%s  %-6s expected=%-20s actual=%s%n",
                    ok ? "PASS" : "FAIL", id, want, got);
        }
        System.out.println("=== " + (records.size() - failures) + "/" + expected.size() + " passed ===");
        return failures == 0 ? 0 : 1;
    }

    /** 按决定类型统计条数，打印汇总。 */
    private static void printSummary(List<AuditRecord> records) {
        Map<DecisionType, Integer> counts = new LinkedHashMap<>();
        for (AuditRecord r : records) {
            counts.merge(r.decision().type(), 1, Integer::sum);
        }
        System.out.println("--- summary ---");
        counts.forEach((type, n) -> System.out.printf("%-20s %d%n", type, n));
    }
}
