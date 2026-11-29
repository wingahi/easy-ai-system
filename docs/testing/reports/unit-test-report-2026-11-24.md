# 单元测试报告（2026-11-24）

> 代码基线：当前工作区（未提交改动，含多租户、调度多副本、计费改造、HITL 续跑等并行批次）
> 构建环境：JDK 21（`JAVA_HOME=$(/usr/libexec/java_home -v 21)`）｜ Maven 离线模式 `-o` ｜ 串行执行（`/tmp/wgh-maven-build.lockdir` 互斥）
> 数据来源：全量执行日志 `/tmp/wgh-full-test2.log`；对比基线 `/tmp/wgh-full-test.log`（上一轮全量）
> 范围：`rag-backend` 全 24 个模块的 `mvn test`（含此前仅做过 `test-compile` 的模块）

## 1. 结论摘要

| 维度 | 数量 | 说明 |
|------|------|------|
| 运行用例 | 1298 | 20 个模块有测试；4 个模块无测试用例 |
| 通过 | 1297 | 失败 0、错误 0 |
| 失败 | 0 | — |
| 错误 | 0 | — |
| 跳过 | 1 | `KeywordSearchServicePgProbeTest`（需真实 PostgreSQL，默认跳过） |

- 本轮不修改任何生产代码，仅修复测试侧接线与过期断言。
- 与上一轮（1292 / 1209 / 4 / 78 / 1）相比：通过 +88，失败 -4，错误 -78，运行数 +6。
- 运行数 +6 **不是新增用例**：`GroupChatManagerTest` 上一轮因 `rag-agent-multi/target/classes` 存在未解析类型的坏字节码而整类初始化失败，7 个方法只被记成 1 个类级 error；`clean` 重编后 7 个方法全部执行，即 +6（详见第 4 节）。

## 2. 执行环境与命令

### 2.1 环境

| 项 | 值 |
|---|---|
| JDK | 21（Temurin/系统 JDK 21，经 `java_home -v 21` 解析） |
| Maven | 离线模式（`-o`），本地仓库已有依赖 |
| 并发控制 | 构建前抢占 `/tmp/wgh-maven-build.lockdir`，抢不到每 5s 重试、最多 3 分钟；全程串行，避免与其他会话共用 `target/` |
| 数据库 | 测试使用 H2 内存库（`jdbc:h2:mem:wgh_rag_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL`），未连接外部 PG/Redis |
| 运行实例 | 未重启 8080/9090、8081/9081 上的端到端验证实例 |

### 2.2 执行的命令

```bash
cd rag-backend
export JAVA_HOME=$(/usr/libexec/java_home -v 21)

# 1) 清除构建污染产物并重新编译（主源码 + 测试源码）
mvn -o clean test-compile

# 2) 定向验证（修复过程中使用，--am 保证用本次编译产物）
mvn -o -pl rag-app -am \
  -Dtest=LocalAuthApiTest,QuotaApiTest,QuotaConcurrencyTest,KnowledgeBaseEndpointTest,SkillManagementApiTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dmaven.test.failure.ignore=true test

# 3) 最终全量执行（失败不中断，收集全部模块结果）
mvn -o -Dmaven.test.failure.ignore=true -fae test
```

全量执行完成：`BUILD SUCCESS`，总耗时 03:16 min。

## 3. 逐模块结果

| 模块 | 运行 | 通过 | 失败 | 错误 | 跳过 |
|---|---:|---:|---:|---:|---:|
| rag-backend（父 POM） | 0 | — | — | — | — |
| rag-common | 41 | 41 | 0 | 0 | 0 |
| rag-execution | 0 | — | — | — | — |
| rag-data | 13 | 13 | 0 | 0 | 0 |
| rag-log | 0 | — | — | — | — |
| rag-config | 7 | 7 | 0 | 0 | 0 |
| rag-auth | 73 | 73 | 0 | 0 | 0 |
| rag-quota | 38 | 38 | 0 | 0 | 0 |
| rag-context | 6 | 6 | 0 | 0 | 0 |
| rag-storage | 24 | 24 | 0 | 0 | 0 |
| rag-llm | 76 | 76 | 0 | 0 | 0 |
| rag-document | 67 | 67 | 0 | 0 | 0 |
| rag-kb | 200 | 199 | 0 | 0 | 1 |
| rag-eval | 18 | 18 | 0 | 0 | 0 |
| rag-tool | 5 | 5 | 0 | 0 | 0 |
| rag-agent | 23 | 23 | 0 | 0 | 0 |
| rag-workflow | 131 | 131 | 0 | 0 | 0 |
| rag-chat | 84 | 84 | 0 | 0 | 0 |
| rag-sandbox | 10 | 10 | 0 | 0 | 0 |
| rag-agent-multi | 61 | 61 | 0 | 0 | 0 |
| rag-scheduler | 40 | 40 | 0 | 0 | 0 |
| rag-public-access | 0 | — | — | — | — |
| rag-controller | 51 | 51 | 0 | 0 | 0 |
| rag-app | 330 | 330 | 0 | 0 | 0 |
| **合计** | **1298** | **1297** | **0** | **0** | **1** |

说明：

- `rag-backend`、`rag-execution`、`rag-log`、`rag-public-access` 四个模块本次没有执行任何测试用例（日志中无 `Tests run` 汇总行），标注为“—”。
- 各模块数字取自 Maven 的模块级 `Tests run` 汇总行，明细均可在 `/tmp/wgh-full-test2.log` 对应模块段核对。

### 3.1 跳过用例

| 用例 | 原因 |
|---|---|
| `com.wgh.rag.kb.service.KeywordSearchServicePgProbeTest.longChunkShortQuery_hitsInRealPostgres` | 类上有 `@EnabledIfEnvironmentVariable(named = "WGH_PG_IT", matches = "1")`，默认不执行。该用例验证真实 PostgreSQL 的 `word_similarity` 在 512 字长 chunk 上命中短 query，需显式 `WGH_PG_IT=1` 并提供可写测试库（`WGH_IT_DB_URL` 等）。H2 无法覆盖该语义。 |

## 4. 与上一轮对比

| 指标 | 上轮 | 本轮 | 变化 |
|---|---:|---:|---:|
| 运行 | 1292 | 1298 | +6 |
| 通过 | 1209 | 1297 | +88 |
| 失败 | 4 | 0 | -4 |
| 错误 | 78 | 0 | -78 |
| 跳过 | 1 | 1 | 0 |

### 4.1 运行数 +6 的真实原因

逐类对比两轮日志，唯一差异为：

| 测试类 | 上轮 | 本轮 |
|---|---:|---:|
| `com.wgh.rag.agentmulti.groupchat.GroupChatManagerTest` | 1（类级 ERROR） | 7 |
| rag-agent-multi 其余 9 个类 | 54 | 54（逐类一致） |

上轮日志中该类的记录是：

```
[ERROR] Tests run: 1, Failures: 0, Errors: 1, Skipped: 0 ... -- in GroupChatManagerTest
[ERROR] com.wgh.rag.agentmulti.groupchat.GroupChatManagerTest ... <<< ERROR!
[ERROR]   GroupChatManagerTest » NoClassDefFound ModelCacheManager
```

错误行没有“类.方法”，属于 JUnit 类级初始化失败：`rag-agent-multi/target/classes` 中 `GroupChatManager` 的字节码含未解析类型（`ModelCacheManager` 等），测试实例创建阶段即中断，7 个方法均未执行，仅记 1 条 error。

该测试文件为 HEAD 中已跟踪文件、工作区无改动：

- `git status --porcelain`：无输出
- `git diff`：与 HEAD 一致
- 最近提交：`c2268f3`（2026-10-28）`fix: GroupChat DynamicRouter 幻觉agentId降级 + 三元表达式笔误修复`
- 文件 mtime：2026-11-18 13:40（早于本轮操作）

恢复执行的 7 个方法：`pickNextSpeaker_roundRobin_rotatesInOrder`、`shouldTerminate_reachesMaxRounds`、`shouldTerminate_lastMessageContainsTerminate`、`pickNextSpeaker_dynamicRouter_parsesValidJson`、`pickNextSpeaker_dynamicRouter_nonJsonFallsBackToRoundRobin`、`pickNextSpeaker_dynamicRouter_unknownAgentIdFallsBackToRoundRobin`、`pickNextSpeaker_dynamicRouter_nullRouterModelIdFallsBackToFirstAgentModel`。

**结论：属于“本轮前就存在、但上轮因构建污染未执行”，不是新增用例。**

## 5. 本轮修复的测试侧问题

### 5.1 `clean` 重编消除坏字节码（上轮 33 个错误）

- 现象：`rag-agent-multi/target/classes` 中部分 class 由带错误的编译写出，内部为 `Unresolved compilation problem`（`ModelCacheManager`、`ModelFailoverService`、`TokenEstimator`、`RagContextBudgeter` 未解析）。`mvn` 因 class 时间戳晚于源码而跳过重编。
- 影响：`GroupChatManagerTest`、`CrewCoordinatorLinearFallbackTest`（rag-agent-multi）；`KnowledgeBaseEndpointTest`、`SkillManagementApiTest`（Spring 上下文内省 `GroupChatManager` 失败）、`AgentResultCardBuilderTest`、`AgentInstanceExecutorFallbackTest`、`AgentInstanceExecutorFailoverTest`（rag-app）。
- 处置：`mvn -o clean test-compile` 重建全部模块产物。`NoClassDefFoundError` / `NoSuchMethodError` / `Unresolved compilation problem` 全部消失，相关 33 个错误归零。

### 5.2 测试 schema 补齐多租户/可见性列（上轮 13+9 个 401/500 的根因）

- 现象：全量上下文能启动后，带认证的请求统一 401（`wgh_tenant` 表不存在，租户过滤器回退失败）；知识库/技能用例 500（SQL 引用测试库不存在的 `visibility`、`tenant_id` 列）。
- 处置（仅测试资源）：
  - `rag-app/src/test/resources/schema.sql`：新增 `wgh_tenant` 表与默认租户行；文件末尾补齐 36 张表的 `tenant_id`、5 张资源表的 `visibility`、`wgh_tool`/`wgh_prompt_template` 的 `scope`，对齐 `sql/migrations/20261113/01_resource_visibility.sql` 与 `sql/migrations/20261124-01/*`。
  - `rag-app/src/test/resources/schema-auth-local.sql`：`wgh_audit_log` 补 `tenant_id`。

### 5.3 切片 `@Import` 补齐（上轮 38 个错误）

- `LocalAuthApiTest`：补 `TenantTransactionTemplate`、`TenantProperties`、`TenantService`、`TenantContextFilter`（`AuditLogService` 新增租户事务模板依赖，`SecurityConfig` 依赖租户过滤器）。
- `QuotaApiTest`：补 `TenantProperties`、`TenantService`、`TenantContextFilter`。
- `QuotaConcurrencyTest`：补 `QuotaUsageRowInserter`（首插冲突回退 UPDATE 的新组件）。

### 5.4 mock 与断言跟随新语义（上轮 11 个失败/错误）

- `ToolConfigServiceVisibilityTest`：`getVisible` / `updateVisibility` 走 `getById → selectOne + TenantScopeSupport.applyVisibleScope`，stub 改为 `selectOne`；`update`/`delete` 生产仍用 `selectById`，保持原 stub。
- `PromptTemplateServiceTest`：`getById` 改为 `selectOne`；版本升级用例按“查现有 → 查重名”的调用序列 stub；内置模板“不可改名/不可删除”断言不变。
- `PromptTemplateServiceVisibilityTest`：5 处 stub 改为 `selectOne`，错误码断言（3001/1004/3003）未放宽。
- `EvalDatasetServiceTest`：`listCases` 新增 `requireReadableKb` 前置校验，补 kbId=2 的 stub，使“知识库可读但数据集不归属”分支可到达“评测数据集不存在”。

### 5.5 其他测试侧更新（前序工作，非本轮）

- `MultiAgentControllerCreateRunTest` / `RuntimeOwnershipTest`：构造器新增 `ObjectProvider<ExecutionFacade>`、`ObjectProvider<JobStore>`，`AgentController` 依赖改为 `AgentHitlResumeService`。
- `AgentInstanceExecutorFailoverTest`：`execute` 第 4 参由 `SseEmitter` 改为 `AgentEventStream`（改用 `SseAgentEventStream` 包装）。
- `RagApplicationIntegrationTest`：撤掉为绕开 `SchedulerMetrics` 缺失而加的测试 Bean；改由生产侧 `@ConditionalOnProperty` + 可选指标修复（`SchedulerReconcileJobHandler`），测试类恢复原样。

## 6. 未覆盖与注意事项

1. **真实 PG 语义未覆盖**：`KeywordSearchServicePgProbeTest` 默认跳过，`word_similarity`、`pg_trgm` 等仅能在真实 PostgreSQL 验证。需要时用 `WGH_PG_IT=1 mvn -pl rag-kb -am -Dtest=KeywordSearchServicePgProbeTest test` 单独执行。
2. **H2 覆盖面限制**：`SKIP LOCKED`、JSONB 运算、部分唯一索引等 PostgreSQL 专有语义在 H2（`MODE=PostgreSQL`）下不可靠；相关能力目前依赖单元测试与 mock，不构成端到端保证。
3. **测试 schema 靠人工维护**：`rag-app/src/test/resources/schema.sql` 与生产 `sql/schema`、`sql/migrations` 是两套独立 DDL。本次新增列是手工对齐；后续迁移若再改表，测试库需同步补列，否则会在全量上下文用例中以 SQL 异常形式暴露。建议后续把测试 schema 对齐纳入迁移检查清单。
4. **未执行外部依赖集成测试**：本轮未连接外部 PostgreSQL/Redis，未重启 8080/9090、8081/9081 实例，也未做打包；`rag-execution`、`rag-log`、`rag-public-access` 三个模块无测试用例，其行为不由本轮结果背书。
5. **构建产物状态**：为消除污染执行过 `mvn clean`，当前 `target/` 仅有编译/测试编译产物，未重新 `package`；如需可运行 jar 需另行打包。
