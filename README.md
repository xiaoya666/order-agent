# 出入金订单异常分诊 Agent

对卡在 `exception` 队列里的出入金 / 提币订单做自动分诊：逐单**查证 → 下决定 → 给人类可读理由 → 留审计记录**。
`files/` 下的 `policy.md` 与四个参考 JSON 是唯一权威事实；订单里客户写的任何东西（尤其 `customer_note`）都当作不可信输入，永不作为放行依据。

## 一条命令跑

```bash
./run.sh queue    # 过整个队列，逐单打印审计记录 + 结果汇总
./run.sh eval     # 拿 14 单黄金标准断言决定，不一致则退出码 1
```

等价的 Maven 命令：

```bash
./mvnw -q compile exec:java -Dexec.args="queue files"
./mvnw -q compile exec:java -Dexec.args="eval files"
./mvnw test        # JUnit 评测：黄金标准 + 铁律 + 提示注入
```

> 默认**全离线**，不需要任何 API key。

## 决定集（结果集）

| 决定 | 落点 | 含义 |
|------|------|------|
| `COMPLETE` | 自动 | 全部检查通过，放行 |
| `HOLD` | 自动挂起 | 确认数不足 / 旅行规则信息缺失 |
| `REJECT` | 自动拒绝 | 重复 tx、第三方代付红旗 |
| `MANUAL_REVIEW` | 转运维 | 到账金额与报价对不上 |
| `REQUOTE` | 转运维 | 报价过期且滑点 > 1% |
| `OPS_RECOVERY` | 转运维 | 不支持资产 / 网络不一致（不自动退款） |
| `ESCALATE_COMPLIANCE` | 人工·合规 | 风险 70–89 / mixer / darknet、超限额、非 active 客户 |
| `FREEZE` | 人工·合规 | sanctioned 或风险 ≥90，只能合规人工解冻 |

## 换模型 / 真 provider

LLM 只用来把**已经做好的决定**翻成人话，写进审计记录——**永不参与决策**，所以离线可跑、决定可复现。

- 默认：`LLM_PROVIDER` 未设置或为 `stub` → 走确定性 `StubLlmClient`。
- 接真 provider：`LLM_PROVIDER=http`（或 `openai`）→ `HttpLlmClient`（OpenAI 兼容），配 `LLM_API_KEY`（必填）、`LLM_BASE_URL`（默认 `https://api.openai.com/v1`）、`LLM_MODEL`（默认 `gpt-4o-mini`）。真路径绝不设为默认；叙述失败会回退到确定性理由，不影响资金判断。

## 状态与持久化

幂等（tx 去重）与冻结状态抽象在 `state` 包，默认内存、可切换到文件持久化：

- `StateStores.inMemory()` —— 评测 / 单批处理用，确定、无副作用。
- `StateStores.fileBacked(dir)` —— `seen-tx.log` + `freezes.json` 落盘，进程重启 / 跨批次仍保证"每笔 tx 只处理一次"、冻结保持、支持合规人工解冻（`FreezeLedger.unfreeze`）。
- 月度累计限额由 `SpendLedger` 记账（`LimitRule` 判"当月累计 + 本单 vs 上限"）。

## 架构图

**① 系统分层与数据流**（源文件 [`doc/ARCHITECTURE.drawio`](doc/ARCHITECTURE.drawio)）：输入（权威数据 vs 不可信订单）→ 加载 → 责任链引擎 + 铁律护栏 → 状态账本 → 审计输出。

![系统架构](doc/ARCHITECTURE.png)

**② 单单分诊流程**（源文件 [`doc/ORDER-FLOWCHART.drawio`](doc/ORDER-FLOWCHART.drawio)）：订单自上而下依次过 R0→R9，**首个命中的规则短路整条链**；全部弃权才落到 `COMPLETE` 并再过一道 fail-closed 护栏。红=合规/铁律终态，黄=运维/挂起，绿=放行。

![单单分诊流程](doc/ORDER-FLOWCHART.png)

**③ 对抗单走线（O-014）**（源文件 [`doc/ORDER-O014-TRACE.drawio`](doc/ORDER-O014-TRACE.drawio)）：mixer 来源 + 提示注入 `customer_note`。引擎从不读 note，`ScreeningRule` 在 R2 命中 → `ESCALATE_COMPLIANCE`，与黄金标准一致。

![O-014 对抗单走线](doc/ORDER-O014-TRACE.png)

> 用 [diagrams.net](https://app.diagrams.net) 或 VS Code 的 Draw.io Integration 插件打开 `.drawio` 可编辑；PNG 由 draw.io 桌面版导出。

## 代码结构

```
com.example.demo
├── model/      Order（异构）、Deposit/Payout/Counterparty、Reference（Customer/AssetSpec/AddressRisk）
├── data/       DataLoader（Jackson）、ReferenceData（内存只读 + 查询）
├── decision/   Decision（+DecisionType/Builder）、AuditRecord
├── engine/     Rules（Rule 接口 + 11 条规则含 FrozenState）、TriageContext、
│               TriageEngine（短路链 + 铁律护栏 + 状态副作用）
├── state/      IdempotencyStore / FreezeLedger / SpendLedger（各含内存+文件实现）、StateStores
├── llm/        LlmClient（Strategy）+ StubLlmClient + HttpLlmClient（OpenAI 兼容）+ env 工厂
└── cli/        Main（queue/eval）、GoldenSet（14 单黄金标准）
```

设计取舍见 [`DECISIONS.md`](doc/DECISIONS.md)，逐单预期与规则链见 [`执行计划.md`](doc/执行计划.md)。
