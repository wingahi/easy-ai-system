# 单元测试报告（2026-11-29 · SQL 下沉 MyBatis XML 回归）

> 代码基线：当前工作区（含本批 SQL 迁移，以及并行批次未提交改动：多租户 RLS、调度中心、前端权限收口等）
> 构建环境：JDK 21（`JAVA_HOME=$(/usr/libexec/java_home -v 21)`）｜ Maven 离线模式 `-o` ｜ 串行执行（`/tmp/wgh-maven-build.lockdir` 互斥）
> 数据来源：全量执行日志 `/tmp/wgh-full-test.log`；各模块 `target/surefire-reports/TEST-*.xml`
> 范围：`rag-backend` 全 24 个模块的 `mvn test`

## 1. 结论摘要

| 维度 | 数量 | 说明 |
|------|------|------|
| 运行用例 | 1301 | 20 个模块有测试；4 个模块无测试用例 |
| 通过 | 1300 | 失败 0、错误 0 |
| 失败 | 0 | — |
| 错误 | 0 | — |
| 跳过 | 1 | `KeywordSearchServicePgProbeTest`（需真实 PostgreSQL，默认跳过） |
| 测试类 | 236 | — |

- **不存在与本次 SQL 迁移相关的失败或错误**：失败与错误均为 0，`BUILD SUCCESS`。
- 本次迁移未新增用例；`TagServiceTest` 仅把 `JdbcTemplate` mock 替换为新 `TagRelationMapper` mock，断言与用例数不变。
- 较 2026-11-24 记录（1298 / 1297 / 0 / 0 / 1）运行数 +3（`rag-auth` +2、`rag-app` +1），来自工作区并行批次，与本批 SQL 迁移无因果关系。

## 2. 执行环境与命令

| 项 | 值 |
|---|---|
| JDK | 21（`java_home -v 21` 解析） |
| Maven | 离线模式（`-o`），本地仓库已有依赖 |
| 并发控制 | 抢占 `/tmp/wgh-maven-build.lockdir`，全程串行，避免与其他会话共用 `target/` |
| 数据库 | H2 内存库（`jdbc:h2:mem:wgh_rag_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL`），未连接外部 PG/Redis |
| 运行实例 | 未重启 8080/9090、8081/9081 上的实例，未执行 `install/package/clean` |

```bash
cd rag-backend
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
mvn -o -fae -Dmaven.test.failure.ignore=true test
```

全量执行完成：`BUILD SUCCESS`，总耗时 03:13 min（2026-11-29 15:04:10 +08:00）。

## 3. 逐模块结果

| 模块 | 运行 | 通过 | 失败 | 错误 | 跳过 |
|---|---:|---:|---:|---:|---:|
| rag-backend（父 POM） | 0 | — | — | — | — |
| rag-common | 41 | 41 | 0 | 0 | 0 |
| rag-execution | 0 | — | — | — | — |
| rag-data | 13 | 13 | 0 | 0 | 0 |
| rag-log | 0 | — | — | — | — |
| rag-config | 7 | 7 | 0 | 0 | 0 |
| rag-auth | 75 | 75 | 0 | 0 | 0 |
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
| rag-app | 331 | 331 | 0 | 0 | 0 |
| **合计** | **1301** | **1300** | **0** | **0** | **1** |

说明：`rag-backend`、`rag-execution`、`rag-log`、`rag-public-access` 四个模块无测试用例，标注为“—”。

### 3.1 跳过用例

| 用例 | 原因 |
|---|---|
| `com.wgh.rag.kb.service.KeywordSearchServicePgProbeTest.longChunkShortQuery_hitsInRealPostgres` | 类上 `@EnabledIfEnvironmentVariable(named = "WGH_PG_IT", matches = "1")`，默认不执行；验证真实 PostgreSQL 的 `word_similarity` 语义，H2 无法覆盖。需要时用 `WGH_PG_IT=1` + 可写测试库单独执行。 |

## 4. 本次改动与验证的对应关系

本批改动只做 SQL 位置迁移，不改变 SQL 语义、事务边界与租户上下文，因此验证重点是「编译 + XML 可加载 + 绑定完整 + 相关用例不回归」。

| 验证项 | 结果 | 证据 |
| --- | --- | --- |
| 全量编译（24 个模块） | 通过 | 第 2 节命令中的 `test` 阶段（含 `compile`/`test-compile`） |
| 25 个 Mapper XML 语句 id 与接口方法一一对应 | 通过（0 处不匹配） | 脚本比对 `src/main/resources/mapper/**/*.xml` 与对应接口（`default` 方法除外） |
| XML 实际被 MyBatis 解析加载 | 通过 | `QuotaApiTest` 以 H2 启动上下文，`mapper-locations` 扫描并加载全部 XML |
| 标签关系表 SQL 迁入 `TagRelationMapper` | 通过 | `TagServiceTest`（mock 已同步切换，用例数与断言不变） |
| 关键词检索 SQL 迁入 `PgVectorJdbcSql` | 通过 | `KeywordSearchServiceTest`（保留 SQL 文本与参数顺序断言） |
| 向量表动态 SQL 迁入 `PgVectorJdbcSql` | 通过 | `VectorStoreServiceContentHashTest`、`VectorStoreServiceCacheTest` |
| 配额/鉴权/调度/工作流/Agent SQL 迁入 XML | 通过 | 对应模块全量用例（rag-quota 38、rag-auth 75、rag-scheduler 40、rag-workflow 131、rag-agent 23、rag-agent-multi 61） |

### 4.1 迁移范围

- 23 个 Mapper 接口的注解 SQL（`@Select/@Insert/@Update/@Delete`）全部下沉到各模块 `src/main/resources/mapper/<module>/*.xml`，共 25 个 XML（含新增 `TagRelationMapper`、`TenantCodeMapper`）。
- `TagService` 关系表 JdbcTemplate SQL 改为 `TagRelationMapper`（接口级 `@InterceptorIgnore(tenantLine=true)`，保持原先“不走租户插件”的语义）。
- 保留在 Java 的裸 JDBC SQL 收敛到 4 个专用类：`PgVectorJdbcSql`（rag-kb）、`TenantJdbcSql`（rag-data）、`PgVectorExtensionSql`（rag-config）、`QuotaJdbcSql`（rag-quota）。

## 5. 未覆盖与注意事项

1. **H2 覆盖面限制**：`FOR UPDATE SKIP LOCKED`、JSONB 运算符、`make_interval`、部分唯一索引等 PostgreSQL 专有语义在 H2（`MODE=PostgreSQL`）下不可靠。作业领取、调度回收、JSONB 聚合等语句虽已迁入 XML，但本轮的通过率不构成真实 PostgreSQL 上的行为背书。
2. **真实 PG 用例仍跳过**：`KeywordSearchServicePgProbeTest` 需 `WGH_PG_IT=1` 与可写测试库。
3. **动态 SQL 无法静态校验**：`<if>/<foreach>` 的运行时拼接仅在对应分支被用例触达时验证；管理端分页筛选（退款异常列表）等未在 H2 用例中走全部分支。
4. **未执行外部依赖集成测试**：未连接外部 PostgreSQL/Redis，未重启前后端实例，未做打包。

## 6. 结论

- 全量 24 模块：**1301 用例、1300 通过、0 失败、0 错误、1 跳过**，`BUILD SUCCESS`。
- **无与本批 SQL 迁移相关的失败/错误**；`rag-kb`、`rag-auth`、`rag-quota`、`rag-scheduler`、`rag-workflow` 等改动集中的模块均全绿。
- 迁移的前置验证（XML 加载、语句绑定、编译）全部通过；真实 PostgreSQL 专有语义仍依赖后续 E2E / 联调环境背书。

## 7. 分享链接修复后的定向回归（2026-11-30 追加）

聊天窗口分享链接统一到 `wgh_share_link` 后，补充以下验证（未重跑全量，避免影响运行中的 E2E 环境）：

| 验证项 | 命令/范围 | 结果 |
| --- | --- | --- |
| 编译 | `mvn -DskipTests clean compile`（JDK 21，24 模块） | `BUILD SUCCESS` |
| 公开访问既有用例 | `PublicAccessUnitTest`（19）+ `PublicAccessRedisSecurityTest`（12） | 31/31 通过，0 失败 0 错误 |
| 新增窗口链接用例 | `ShareLinkWindowLinkUnitTest`（复用未过期记录、过期/吊销后新建、批量吊销） | 3/3 通过，0 失败 0 错误 |
| 聊天窗口服务用例 | `ChatWindowServiceOwnershipTest`、`ChatWindowServiceVisibilityTest`（rag-chat 模块） | 模块 `BUILD SUCCESS` |

新增用例文件：`rag-app/src/test/java/com/wgh/rag/publicaccess/ShareLinkWindowLinkUnitTest.java`。
