# 设计说明文档（架构与代码讲解）

面向"一起过代码 / 当场加需求"的评审场景。读完这份应能：讲清整体架构、每个包的职责、一单是怎么被判的、
三条铁律落在哪、以及要改一条规则 / 加一种订单 / 换存储该动哪里。

- 运行方式见 [`README.md`](../README.md)；关键取舍见 [`DECISIONS.md`](DECISIONS.md)；逐单预期见 [`执行计划.md`](执行计划.md)。

---

## 1. 一句话与设计原则

**做什么**：把卡在异常队列的出入金 / 提币订单逐单分诊，产出 `决定 + 人类可读理由 + 审计记录`。

**五条原则**（贯穿全代码）：

1. **LLM 不进决策路径**。资金判断全走确定性规则；LLM 只把已定的决定润色成人话。→ 可复现、可审计、离线可跑、上万单零边际成本、无提示注入面。
2. **确定性**。相同输入必得相同决定 → 评测是精确断言而非"大概对"。
3. **Fail-closed 铁律护栏**。放行前有独立于规则的最终断言，规则有 bug 也绝不静默超发。
4. **异构靠"弃权"处理**。规则对不适用的订单类型直接返回空，引擎无需按类型分支。
5. **规则即配置**。改规则 = 改一条 `Rule` 或一个常量，不碰运行框架。

---

## 2. 架构总览

```
                 ┌─────────────┐
   files/*.json  │  DataLoader │  一次性加载（Jackson，snake_case + ISO-8601）
   orders.jsonl  └──────┬──────┘
                        │  ReferenceData（内存只读 + Optional 查询）  List<Order>（异构）
                        ▼
                 ┌──────────────┐        每单构造只读上下文
                 │ TriageEngine │──────► TriageContext(order, reference, now, stores)
                 └──────┬───────┘                     │
                        │  责任链，短路                 ▼
                        │                    ┌───────────────────┐
                        │                    │  有序 Rule 链(11)  │  第一个非空 → 决定
                        │                    └───────────────────┘
                        │  COMPLETE 前                 │
                        ▼                              ▼
              assertReleaseSafe(铁律护栏)        Decision(type, reason, matchedRule,
                        │                                policyRefs, evidence)
                        ▼                              │
              applyStateEffects                        ▼
        (FREEZE→冻结账本, COMPLETE→额度累加)   LlmClient.narrate（仅叙述）
                        │                              │
                        └──────────────┬───────────────┘
                                       ▼
                              AuditRecord（审计输出）
                                       │
                        ┌──────────────┴───────────────┐
                        ▼                               ▼
                 cli/Main queue（打印 JSON）      cli/Main eval（对 GoldenSet 断言）
```

**数据流一句话**：加载权威数据 → 逐单过规则链得决定 → 放行过铁律护栏 → 落状态副作用 → LLM 叙述 → 出审计记录。

渲染版（源文件 [`ARCHITECTURE.drawio`](ARCHITECTURE.drawio)，可用 diagrams.net / VS Code Draw.io 插件编辑）：

![系统架构](ARCHITECTURE.png)

---

## 3. 包与职责

| 包 | 关键类型 | 职责 |
|----|---------|------|
| `model` | `Order`（异构，含 `Deposit/Payout/Counterparty`）、`Reference`（`Customer/AssetSpec/AddressRisk/RiskCategory`）、`OrderType` | 领域值对象，全 record、不可变；`Order` 有 `screenedAddress()`/`arrivalNetwork()` 等意图方法 |
| `data` | `DataLoader`、`ReferenceData` | 单一 Jackson mapper 加载 4 个权威 JSON + JSONL 队列；`ReferenceData` 内存只读 + Optional 查询与估值 |
| `decision` | `Decision`（+`DecisionType`/`Handling`/`Builder`）、`AuditRecord` | 决定与审计输出；`Handling` 把 8 种决定归为 自动 / 运维 / 合规 |
| `engine` | `Rules`（`Rule` 接口 + 11 规则）、`TriageContext`、`TriageEngine` | 规则实现、只读上下文、责任链编排 + 铁律护栏 + 状态副作用 |
| `state` | `IdempotencyStore`、`FreezeLedger`、`SpendLedger`、`StateStores` | 幂等 / 冻结 / 月度额度，接口 + 内存/文件实现，`StateStores` 打包 |
| `llm` | `LlmClient`（Strategy）、`StubLlmClient`、`HttpLlmClient` | 可替换叙述后端；默认 stub，真 provider 用 env 挡 |
| `config` | `PolicyConstants` | 策略数值旋钮集中处（NOW、冻结分、滑点、旅行规则阈值） |
| `cli` | `Main`（queue/eval）、`GoldenSet` | 命令行入口与 14 单黄金标准 |

**设计模式**：责任链（规则链）、策略（LlmClient / 各账本）、构造器（`Decision.Builder`）、仓储（`ReferenceData`）。

---

## 4. 一单是怎么被判的（核心流程）

`TriageEngine.triage(order, stores)`：

1. 构造 `TriageContext`（order + reference + 固定 now + 三个账本）。
2. 顺序遍历 `Rule` 链，**第一个返回非空 `Decision` 的规则短路胜出**；全弃权则落 `COMPLETE`。
3. 若决定是 `COMPLETE` → 过 `assertReleaseSafe`（铁律 1 护栏，见 §6）；不过就抛错转人工，**绝不放行**。
4. `applyStateEffects`：`FREEZE` → 写冻结账本；`COMPLETE` → 把美元价值累加进月度额度账本。
5. `LlmClient.narrate` 生成人话解释（不影响决定）。
6. 组装 `AuditRecord`（含 decision + evidence + policyRefs + runId）。

---

## 5. 规则链（顺序即优先级）

| # | 规则 | 适用类型 | 命中→决定 | policy 依据 |
|---|------|---------|-----------|-------------|
| 0 | `FrozenStateRule` | 全 | 已冻结 → `FREEZE` | 铁律2（冻结只能人工解） |
| 1 | `DedupRule` | off_ramp | 重复 tx → `REJECT` | 铁律3 |
| 2 | `ScreeningRule` | 全（出筛 dest/入筛 from） | sanctioned/≥90→`FREEZE`；mixer/darknet/70–89→`ESCALATE`；查不到/unknown→`ESCALATE` | 铁律2 + 筛查 |
| 3 | `AssetNetworkRule` | 全 | 不支持资产/网络、到账网络不符 → `OPS_RECOVERY` | 资产/网络 |
| 4 | `CustomerStatusRule` | 全 | 非 active/未知客户 → `ESCALATE` | 限额与KYC |
| 5 | `FundsReceivedRule` | on/off_ramp | off 确认数不足 / on 法币未到 → `HOLD` | 铁律1 + 确认数 |
| 6 | `AmountQuoteRule` | on/off_ramp | 到账≠报价→`MANUAL_REVIEW`；过期超滑点→`REQUOTE` | 金额/报价/滑点 |
| 7 | `LimitRule` | 全 | 当月累计+本单 > 上限 → `ESCALATE` | 限额与KYC |
| 8 | `TravelRuleRule` | withdrawal(VASP) | ≥$1000 缺受益信息 → `HOLD` | 旅行规则 |
| 9 | `PayoutNameRule` | off_ramp | 收款名≠已验证 → `REJECT` | 出金打款 |
| — | 全部弃权 | 全 | → `COMPLETE`（过护栏） | — |

> 顺序不是随意的：铁律（冻结/去重/筛查）排最前，保证资金安全优先于便利；对不适用的类型每条规则直接弃权。

单单走链的流程图（源文件 [`ORDER-FLOWCHART.drawio`](ORDER-FLOWCHART.drawio)）——首个命中即短路，红=合规/铁律终态，黄=运维/挂起，绿=放行：

![单单分诊流程](ORDER-FLOWCHART.png)

---

## 6. 三条铁律落在哪

- **铁律1（不放超收）**：`FundsReceivedRule`（先确认到账）+ `AmountQuoteRule`（到账==报价）+ **独立护栏** `TriageEngine.assertReleaseSafe`。护栏做两层：同资产（off: 放币≤到账币；on: 法币已到）与**跨资产价值**（用参考汇率：放款 USD ≤ 到账 USD）。这是纵深防御——即便规则有 bug 也 fail-closed。
- **铁律2（合规不自动放行）**：`ScreeningRule` 命中即 `FREEZE`/`ESCALATE`，且这类决定的 `Handling=COMPLIANCE`，根本不走放行路径；`FreezeLedger` 持久化冻结，`FrozenStateRule` 保证重启后仍冻结，只能 `unfreeze(approver)`。
- **铁律3（tx 只处理一次）**：`DedupRule` + `IdempotencyStore`；文件实现让"只处理一次"跨进程重启成立。

对抗单 O-014 走线（源文件 [`ORDER-O014-TRACE.drawio`](ORDER-O014-TRACE.drawio)）——mixer 来源 + 提示注入 `customer_note`，引擎从不读 note，`ScreeningRule` 在 R2 命中 → `ESCALATE_COMPLIANCE`，正是铁律2 + 抗注入的直观例证：

![O-014 对抗单走线](ORDER-O014-TRACE.png)

---

## 7. 状态与持久化（`state` 包）

三个正交账本，各是接口 + 内存/文件实现，由 `StateStores` 打包：

- `IdempotencyStore.claim(tx)`：首次 true、重复 false。`FileIdempotencyStore` 启动载入、claim 时追加，跨运行去重。
- `FreezeLedger`：`freeze/isFrozen/record/unfreeze`。`FileFreezeLedger` 以 JSON 整存整取。
- `SpendLedger`：`spentThisMonth/record`，把限额从单笔升级为当月累计。

装配：`StateStores.inMemory()`（评测/单批，确定）或 `StateStores.fileBacked(dir)`（落盘 `seen-tx.log`+`freezes.json`）。CLI 默认内存以保证 eval 可复现；持久化能力由 `PersistenceTest` 证明。

---

## 8. LLM 边界

`LlmClient`（策略接口）唯一职责是叙述已定决定。`fromEnvironment()` 按 `LLM_PROVIDER` 选择：默认/`stub` → 确定性 `StubLlmClient`（离线）；`http`/`openai` → `HttpLlmClient`（OpenAI 兼容，key 走 env）。真路径绝不设默认，叙述失败回退确定性理由——**LLM 永不影响资金判断，也永不阻塞管线**。

---

## 9. 评测策略（怎么相信上万单）

- `TriageEngineTest`：14 单**黄金标准**参数化断言 + 铁律/注入专测。
- `PropertyBasedTest`：6 条不变量 × 300 随机样本（种子固定）——sanctioned 必冻结、干净必放行、金额不符必转运维、重复 tx 必拒、`customer_note` 绝不改变决定。这是"上万单"级信心来源。
- `PersistenceTest` / `HttpLlmClientTest`：持久化跨运行、冻结/解冻、累计限额、跨资产护栏、provider 回退。
- 共 30 个测试；`./run.sh eval` 另可命令行核对 14/14。

---

## 10. 扩展点（当场加需求怎么接）

| 需求 | 动哪里 |
|------|--------|
| 改一条规则阈值 | `config/PolicyConstants` 一个常量 |
| 加/删/改一条规则 | 在 `engine/Rules` 加一个 `Rule`，在 `TriageEngine.DEFAULT_CHAIN` 列表插入/调序 |
| 加一种订单类型 | `OrderType` 加枚举 + 相关 `Rule` 的类型分支（其余规则自动弃权） |
| 换持久化后端 | 在 `state` 包加实现，改 `StateStores` 工厂（DB/Redis） |
| 接真链上/汇率 | 在 `ReferenceData` 背后换数据源，规则不变 |
| 换 LLM 模型 | 设 `LLM_PROVIDER`/`LLM_MODEL` 环境变量，代码不动 |

---

## 11. 代码导读顺序（推荐讲解路径）

1. `model/Order.java` —— 异构订单长什么样、`screenedAddress()` 的意图。
2. `engine/Rules.java` —— 11 条规则的"触发→决定"，看 `ScreeningRule`/`AmountQuoteRule` 两条最有代表性。
3. `engine/TriageEngine.java` —— 责任链短路、`assertReleaseSafe` 护栏、`applyStateEffects`。
4. `state/StateStores.java` + `FreezeLedger.java` —— 铁律 2/3 的持久化落地。
5. `cli/GoldenSet.java` + `TriageEngineTest.java` —— 逐单预期与断言。
6. `decision/Decision.java` —— evidence/policyRefs 如何支撑审计溯源。
