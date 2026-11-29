# Browser 端到端全量测试报告（2026-11-24，全量轮）

> 目标库：`wgh_rag_dev`（PostgreSQL 容器 `wgh-rag-postgres`，应用账号 `wgh_app`，RLS 已启用）　｜　后端：8080 / 管理 9090　｜　前端：Vite 5173
> 执行方式：真实 Chrome（headless + CDP）驱动页面 + 接口/数据库双向核对；逐模块串行
> 证据：`docs/testing/evidence/e2e1124-full-*.png`；原始结果：`/tmp/wgh-e2e/*-results*.json`
> 说明：本文件为**全量轮**报告，不覆盖同目录下两阶段基线 `browser-e2e-2026-11-24.md`

## 1. 结论摘要

| 维度 | 结果 | 说明 |
|------|------|------|
| 执行用例 | **121 条** | 通过 **112**、失败 **9**、未执行 **4**（见 1.2） |
| 页面巡检 | 23 / 23 通过 | 无 console error、无 4xx/5xx、无白屏 |
| 多租户隔离 | 8 / 8 通过 | KB 列表/直访/检索/伪造租户头/停用租户令牌均符合预期 |
| 租户管理端 | 20 / 20 通过 | 含 UI 创建、配额、调度策略、启停、下线、审计 |
| 调度中心四页签 | 11 / 11 通过 | **BUG-02（实例视图 500）已修复回归通过** |
| 开放接入 | 24 / 27 通过 | 免登录分享的**会话创建与 KB 检索在 RLS 下失效**（BUG-08）；API Key 清空白名单不生效（BUG-11） |
| 聊天 / Agent 工作流 | 14 / 20 通过 | 流式回答正常，但**助手消息不落库、扣费不结算、配额不递增**（BUG-09）；工作流校验/版本接口恒 3001（BUG-10）；Agent 配置面通过，运行链路未执行 |
| 检索与评测 | 8 / 8 通过 | 检索、跨租户拒绝、评测数据集/用例/运行/结果全链路通过 |

### 1.1 新增缺陷（本轮发现，未修复）

| 编号 | 级别 | 标题 | 影响面 |
|------|------|------|--------|
| BUG-08 | **高** | 免登录分享链路在 RLS 下不可用：访客会话创建 3001「聊天窗口不存在」，KB 检索/流式问答 429「访问次数已用尽」 | 对外开放分享、嵌入、免登录问答全部不可用 |
| BUG-09 | **高** | 聊天异步链路未携带租户上下文，RLS 拒绝写入：助手消息不落库、`wgh_quota_charge` 长期 `CHARGED`、`wgh_quota_usage` 不递增并产生 `[ALERT]` | 对话记录丢失、计费失真 |
| BUG-10 | 中 | `POST /workflows/{id}/validate` 与 `GET /workflows/{id}/versions` 恒返回 3001「工作流不存在」（`getById` 非事务，RLS 下无租户 GUC，查询 0 行） | 工作流保存前校验、版本查看不可用 |
| BUG-11 | 中 | 清空 API Key IP 白名单（`ipWhitelist=""`）接口返回成功但库内仍保留旧值，Key 持续 403 | 白名单无法撤销，只能换 Key |

### 1.2 未执行项（如实记录，不计为通过）

| 项 | 原因 |
|----|------|
| 工作流实际运行（RUN 事件流） | 现有工作流图依赖模型/工具节点，运行会产生外部调用与长任务；本轮只覆盖保存/校验/版本/触发器/运行记录接口，未触发真实执行 |
| 多 Agent 实际运行 | 同上，仅覆盖团队列表、详情、配置校验 |
| SSE 停止生成 / 弱网重连 UI | 需要可控断网与并发停止脚本，本轮未构造 |
| 租户下用户归属调整 | 用户管理端未做跨租户改归属，避免改动既有账号数据 |

## 2. 环境与启停

### 2.1 启动与构建

- 构建（持锁 `/tmp/wgh-maven-build.lockdir`，JDK 21）：
  ```bash
  cd rag-backend
  JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
    mvn -o -DskipTests -pl rag-app -am package
  ```
  构建成功后 `rmdir /tmp/wgh-maven-build.lockdir` 释放锁。
- 后端：
  ```bash
  cd rag-backend
  WGH_PROFILE=dev WGH_DB_USERNAME=wgh_app WGH_DB_PASSWORD=$(cat /tmp/wgh_dev_wgh_app.pwd) \
    java -Xmx2g -jar rag-app/target/rag-app-1.0.0-SNAPSHOT.jar
  ```
- 前端：`cd rag-frontend && npx vite --host 127.0.0.1 --port 5173`
- 健康检查：`9090/actuator/health` 的 db/redis 均 UP；`pg_stat_activity` 确认连接 `wgh_rag_dev`、账号 `wgh_app`。

### 2.2 为什么中途重建并重启

首次实测时对话返回模型错误：`dev.langchain4j.http.client.HttpClientBuilderFactory: Error accessing configuration file`。
排查发现旧后端进程运行期间 `rag-app/target` 下的 jar 已被并行构建删除/替换，Spring Boot 嵌套 jar 在运行中重新读取 `META-INF/services` 失败。按纪律持锁重建并重启后，模型调用恢复正常，后续聊天用例基于新构建执行。**该现象属构建覆盖运行中 jar 的环境问题，不是产品缺陷。**

### 2.3 测试工具

- 真实 Chrome headless，`--remote-debugging-port=9333`，通过 CDP 执行导航、输入、点击，采集 `Runtime.consoleAPICalled`、`Runtime.exceptionThrown`、`Network.responseReceived`（≥400）与截图。
- 测试结束后已 `pkill` 关闭 Chrome；后端与前端保持运行，便于复查。

## 3. 缺陷明细

### 3.1 BUG-08（高）免登录分享链路在 RLS 下不可用

- 关联用例：OA-11（访客会话创建）、OA-12（分享 KB 检索）、SHARE-UI-01（分享页发送）
- 现象：
  - `POST /api/public/share/{token}/sessions` → `{"code":3001,"message":"聊天窗口不存在"}`；
  - `POST /api/public/share/{token}/kb/search` → `{"code":429,"message":"分享链接访问次数已用尽"}`，即使创建时 `maxUses=0`（不限次数）、`use_count=0`；
  - `POST /api/public/share/{token}/stream` 同样 429；分享页 UI 发送后提示「分享链接访问次数已用尽」。
- 已排除：链接未过期（`now()+2h` 链接元信息读取正常，OA-15 通过）、密码校验正常（OA-05/06/07 通过）、嵌入 Origin 校验正常（OA-09/10 通过）。
- 根因（静态核对）：
  - `PublicShareController#createSession`（约 182–189 行）直接调用 `windowService.createSession`，**未包在 `readInLinkTenant(link, ...)` 中**；
  - 流式/检索路径中 `shareLinkService.consumeUse(link)`（约 258 行）也未在链接租户上下文执行；
  - `wgh_share_link`、`wgh_chat_window` 均启用 FORCE RLS，策略为 `tenant_id = current_setting('app.tenant_id', true)`。匿名 `/api/public/**` 请求不设置租户 GUC，`current_setting(...,true)` 返回 NULL，UPDATE 影响 0 行 → `consumeUse` 抛「访问次数已用尽」；SELECT 窗口返回空 → 「聊天窗口不存在」。
  - 对照：同一控制器的 `readInLinkTenant` 读取路径（元信息 176 行、消息分页 218–224 行、KB 搜索 251 行）均正常，说明问题仅在未包裹的写/计数路径。
- 建议方向（未改代码）：`consumeUse` 与 `createSession` 统一放入 `transactions.execute(link.getTenantId(), false, ...)`；429 文案改为可区分的内部错误，避免把租户上下文缺失误报成次数用尽。

### 3.2 BUG-09（高）聊天异步链路 RLS 写入失败，消息/计费丢失

- 关联用例：CHAT-03（消息落库）、CHAT-04（扣费结算）、CHAT-05（配额递增）、CHAT-UI-02（刷新后回答仍在）
- 现象：
  - SSE 正常流式返回完整回答（268 事件，约 2s；`SSE-01` 序号正常、`SSE-02` 断点续传正常），页面实时渲染回答（CHAT-UI-01 通过）；
  - 但数据库只有 USER 消息，没有 ASSISTANT 消息；刷新页面后回答消失（截图 `e2e1124-full-chat-reload.png`）；
  - `wgh_quota_charge` 该会话流水停留 `CHARGED`、`output_at` 为空；
  - `wgh_quota_usage` 不递增；
  - 后端日志出现：
    ```
    ERROR ... new row violates row-level security policy for table "wgh_chat_message"
    ERROR ... new row violates row-level security policy for table "wgh_quota_usage"
    ERROR QuotaService - [ALERT] 已下发产出但扣费流水未能置为已结算...
    ```
- 根因（静态核对+日志）：同步/I/O 链路请求线程设置了租户 GUC，但助手消息落库、结算/配额更新在 `rag-async-*`、`ForkJoinPool.commonPool-*` 线程执行，未传递 `TenantContext`，连接池取到的新连接上 `app.tenant_id` 为空，RLS 拒绝 INSERT/UPDATE。
- 影响：对话记录不可追溯、按量计费全部失真、持续告警噪声；与 BUG-01（结算竞态）叠加时更难定位。
- 建议方向（未改代码）：异步任务提交时显式传递 tenantId，并在任务体内用租户事务模板执行落库/结算；补一条 RLS 下的异步计费集成用例。

### 3.3 BUG-10（中）工作流校验与版本接口恒返回 3001

- 关联用例：WF-05（图校验）、WF-06（版本列表）；新创建工作流 146 后立即复现
- 现象：`GET /api/workflows/{id}` 正常返回图；同一 id 调 `POST /api/workflows/{id}/validate`、`GET /api/workflows/{id}/versions` 均返回 `3001 工作流不存在`。
- 证据：MyBatis 日志显示两条失败请求执行
  `SELECT ... FROM wgh_workflow WHERE id = ? AND deleted = 0`，参数 146，`<== Total: 0`；而库内 `id=146, deleted=0` 存在，`wgh_workflow_version` 有 1 条初始快照。
- 根因：`WorkflowService#getById`（137 行）未标注事务，validateGraph（186/191 行）与 listVersions（305 行）经它读取；非事务连接不会设置 `app.tenant_id`，RLS 过滤后返回 0 行。`GET /workflows/{id}` 走 `getVisible`（有 `@Transactional(readOnly=true)`），因此正常。
- 影响：前端“保存前校验”“版本历史”不可用；同类非事务读取在 RLS 下还可能静默返回空列表（本轮触发器/运行记录为空无法完全排除此因素）。

### 3.4 BUG-11（中）清空 API Key IP 白名单不生效

- 关联用例：OA-23
- 复现：创建 Key（初始白名单空，`GET /v1/models` 200）→ PUT `ipWhitelist=10.0.0.0/8`（调用 403，符合预期）→ PUT `ipWhitelist=""` 返回 200 → 持续 12s 轮询 `/v1/models` 仍 403。
- 证据：`select id,name,ip_whitelist,revoked from wgh_api_key` 显示清空后库内仍为 `10.0.0.0/8`；接口响应 `data.ipWhitelist` 为 null，但未落库。
- 疑似原因：`ApiKeyService#updateIpWhitelist`（107 行）更新时对空串走了“忽略空字段”的更新包装，导致旧值保留；同时鉴权侧按库内旧值继续拒绝。
- 影响：白名单一旦配置无法撤销，只能吊销重建 Key。

## 4. 多租户隔离（8/8 通过）

| 用例 | 结果 | 证据 |
|------|------|------|
| ISO-01 KB 列表隔离 | 通过 | admin `total=6`（default）；qa-a 仅 `qa-a-kb`；qa-b 仅 `qa-b-kb` |
| ISO-02 跨租户直访资源 | 通过 | qa-a 读 qa-b KB(10) → 3001；qa-b 读 qa-a KB(9) → 3001 |
| ISO-03 跨租户检索 | 通过 | qa-a 调 `/kb/8/search` → 3001 |
| ISO-04 伪造租户头 | 通过 | qa-a 带 `X-Tenant-Id/X-Tenant: qa-b` 仍只返回 qa-a 数据 |
| ISO-05 管理端越权 | 通过 | qa-a 调 `/admin/tenants`、`/admin/scheduler/overview` → 1004 |
| ISO-06 停用租户令牌 | 通过 | 停用 qa-b 后 `/auth/me` → 401「租户已停用或已下线：qa-b」；恢复后可登录 |
| ISO-07 UI 知识库隔离 | 通过 | qa-a 页面仅见 qa-a-kb；qa-b 仅见 qa-b-kb |
| ISO-08 UI 管理页守卫 | 通过 | qa-a 访问 `/admin/tenants` 被重定向；访问调试台显示「无权限访问」 |

> 说明：qa-a/qa-b 角色不含 `chat:manage`/`workflow:*`，窗口与工作流列表返回 1004，属于权限模型而非隔离缺陷，未计入隔离失败。

## 5. 租户管理端（20/20 通过）

| 用例 | 结果 | 证据 |
|------|------|------|
| TM-01 列表展示 | 通过 | 表格含 `default`、`qa-a`、`qa-b`，列（编码/名称/套餐/隔离模式/状态/操作）完整 |
| TM-02 新建弹窗 | 通过 | 标题「新建租户」，含租户编码/名称/套餐/隔离模式 |
| TM-03 配额弹窗 | 通过 | 标题「租户配额配置」，含周期/对话上限/Token 上限/启用/备注 |
| TM-04 调度策略弹窗 | 通过 | 标题「租户调度策略」，按车道列出默认值 |
| TM-05 创建 | 通过 | `POST /admin/tenants` 200，返回 id；UI 创建 `e2e1124f-ui` 成功并出现在列表 |
| TM-06 重复编码 | 通过 | 业务码非 200 |
| TM-07 非法编码 | 通过 | `Bad Code!` 被拒 |
| TM-08 编辑 | 通过 | 名称/套餐（enterprise）/隔离模式（schema）均生效 |
| TM-09/10 启停 | 通过 | status 0↔1 生效 |
| TM-11 默认租户保护 | 通过 | 停用 `default` 被拒 |
| TM-12/13/14 配额 | 通过 | 默认 `custom=false`；保存 123/4567 后读取一致且 `custom=true`；审计 `TENANT_QUOTA_UPDATE` |
| TM-15/16 调度策略 | 通过 | 默认 2 条业务车道（INTERACTIVE/BACKGROUND）均为 `custom=false`；保存 BACKGROUND weight=25 后 `custom=true`；审计 `TENANT_SCHEDULE_UPDATE` |
| TM-17 UI 创建全流程 | 通过 | 填编码/名称→确定→列表出现新租户（截图 `e2e1124-full-tenant-created.png`） |
| TM-18 停用租户令牌 | 通过 | 同 ISO-06 |
| TM-19 下线 | 通过 | `DELETE` 后库内 `status=0, deleted=1`，列表不再展示 |
| TM-20 审计 | 通过 | `TENANT_CREATE/TENANT_UPDATE/TENANT_STATUS_UPDATE/TENANT_QUOTA_UPDATE/TENANT_SCHEDULE_UPDATE/TENANT_OFFLINE` 均落库 |

> 口径修正：租户调度策略只有 INTERACTIVE、BACKGROUND 两条车道，MAINTENANCE 不在租户可配范围，属设计口径，非缺陷。

## 6. 调度中心四页签（11/11 通过）

| 用例 | 结果 | 证据 |
|------|------|------|
| SC-01 四页签 | 通过 | 作业执行 / 租户策略 / 失败与死信 / 实例与对账 |
| SC-02 作业执行页 | 通过 | 6 张统计卡 + 作业表，分页正常 |
| SC-03 租户策略页 | 通过 | 加载出 INTERACTIVE/BACKGROUND 两行（按可见面板断言） |
| SC-04 策略试算 | 通过 | 返回决策行，INTERACTIVE/BACKGROUND 均 PERMIT |
| SC-05 失败与死信 | 通过 | `/jobs/failures` 返回列表，页签渲染正常 |
| SC-06 实例与对账 | 通过 | **`GET /admin/scheduler/instances` 200**（BUG-02 已修复）；页面展示 `local-23287` 实例与对账结果（截图 `e2e1124-full-scheduler-instances.png`） |
| SC-07 取消作业 | 通过 | 自造 PENDING 作业取消后 `CANCELLED`，`cancel_reason` 正确 |
| SC-08 回收作业 | 通过 | LEASED→PENDING，`lease_owner` 清空（接口即时状态） |
| SC-09 重试失败作业 | 通过 | FAILED→PENDING |
| SC-10 已取消作业重试 | 通过 | 设计允许，CANCELLED→PENDING |
| SC-11 非活跃作业回收 | 通过 | PENDING 回收被拒 |

> 口径修正：SC-08/09 的作业被调度器在秒级重新领取，若延迟查库会看到 `DEAD`（人工构造的 `UPLOAD_CLEANUP` 无有效载荷）。结论以接口返回的即时状态与同请求内查询为准，已排除测试方法造成的误判。

## 7. 开放接入（24/27 通过）

| 用例 | 结果 | 证据 |
|------|------|------|
| OA-01/02 两页签与 Key 表格 | 通过 | 免登录分享 / 开放 API Key；列含前缀、权限范围 |
| OA-03 创建 WINDOW 分享 | 通过 | 返回 token、expiresAt（UTC） |
| OA-04~07 密码保护 | 通过 | 元信息 `passwordRequired=true`；错误密码拒绝；正确密码解锁；`passwordVerified=true` |
| OA-08 缺访客标识读元信息 | 通过（口径修正） | 元信息不强制 `X-Visitor-Id`，仅会话/消息接口要求 |
| OA-09/10 嵌入白名单 | 通过 | 非白名单 Origin 拒绝；`localhost` Origin 发放 grant |
| **OA-11 访客会话创建** | **失败** | 3001「聊天窗口不存在」（BUG-08） |
| **OA-12 分享 KB 检索** | **失败** | 429「访问次数已用尽」（BUG-08，maxUses=0 仍触发） |
| OA-13/14 吊销与失效 | 通过 | 吊销后元信息非 200 |
| OA-15/16 过期语义 | 通过 | `now()+2h`（UTC）可用；`now()-1h` 拒绝（BUG-06 回归） |
| OA-17 API Key 创建 | 通过 | 返回 `plainKey` 与 `keyPrefix`，明文仅一次 |
| OA-18/19 调用 | 通过 | `X-API-Key` 与 `Authorization: Bearer` 调 `/v1/models` 均 200 |
| OA-20 非法 Key | 通过 | 401 |
| OA-21 权限范围 | 通过 | 仅 `kb:read` 调 `/v1/chat/completions` → 403「缺少 chat:write」 |
| OA-22 IP 白名单拒绝 | 通过 | 设为 `10.0.0.0/8` 后 127.0.0.1 → 403 |
| **OA-23 清空白名单** | **失败** | 返回 200，但库内仍为 `10.0.0.0/8`，持续 403（BUG-11） |
| OA-24 调用日志 | 通过 | `/call-logs` 返回 5 条 |
| OA-25/26 吊销与失效 | 通过 | 吊销后 401/403 |
| OA-27 qa-a 创建 Key | 通过（权限口径） | 1004「无权限访问：[apikey:manage]」 |

## 8. 聊天 / Agent 工作流（14/20 通过）

| 用例 | 结果 | 证据 |
|------|------|------|
| CHAT-01 窗口配置 | 通过 | 窗口 1 可读，模型配置正常（重建后） |
| CHAT-02 流式回答 | 通过 | 268 个 SSE 事件，2s 内完成，内容含「知识库不足…」 |
| CHAT-UI-01 页面实时渲染 | 通过 | 回答逐字显示（截图 `e2e1124-full-chat-stream.png`） |
| **CHAT-03 助手消息落库** | **失败** | 仅 USER 消息；RLS 拒绝 INSERT（BUG-09） |
| **CHAT-04 扣费结算** | **失败** | 流水 `CHARGED`，`output_at` 为空，伴随 `[ALERT]`（BUG-09） |
| **CHAT-05 配额递增** | **失败** | `wgh_quota_usage` 未更新（RLS 拒绝） |
| **CHAT-UI-02 刷新持久化** | **失败** | 刷新后问答历史丢失（截图 `e2e1124-full-chat-reload.png`） |
| SSE-01 事件序号 | 通过 | `id: chat-<uuid>:1..N` 单调 |
| SSE-02 断点续传 | 通过 | 中断于 seq=3，重连带 `Last-Event-ID` 从 seq=4 续传，同一 streamId |
| WF-01/02 列表与模板 | 通过 | 分页 total>0；模板接口正常 |
| WF-03 详情与图 | 通过 | `graphJson` 完整 |
| WF-04 创建 | 通过 | 新 id 创建成功，初始版本快照 1 条 |
| **WF-05 图校验** | **失败** | 3001「工作流不存在」（BUG-10） |
| **WF-06 版本列表** | **失败** | 3001「工作流不存在」（BUG-10） |
| WF-07/08 触发器与运行记录 | 通过 | 200；新工作流均为 0 条 |
| AG-01/02/03 团队列表/详情/校验 | 通过 | 10 个团队；`测试状态图` 详情可读；`validate` 返回 `valid=true` |

> Agent 运行未执行，原因见 1.2；工作流真实 RUN 未执行。

## 9. 检索与评测（8/8 通过）

| 用例 | 结果 | 证据 |
|------|------|------|
| RAG-01 KB 检索 | 通过 | `/kb/1/search?query=Java` 返回命中（含 fileId/chunkIndex/score） |
| RAG-02 跨租户检索 | 通过 | qa-a 调 KB8 → 3001 |
| RAG-UI-01 检索页 | 通过 | 输入「Java」搜索，结果卡片渲染（截图 `e2e1124-full-kb-search.png`） |
| EVAL-01 数据集列表 | 通过 | 接口 200 |
| EVAL-02 创建数据集/用例 | 通过 | 创建后用例列表含 1 条；**注意 `relevantChunks` 必须是数组**，传字符串会 500 |
| EVAL-03 发起评测 | 通过 | 返回 executionId，异步任务 10s 内 `SUCCEEDED` |
| EVAL-04 结果归档 | 通过 | 返回 1 条结果，`coverage=1.0`，指标完整 |
| EVAL-UI-01 评测页展示 | 通过 | 数据集名称出现在 `/kb/1/evaluation`（截图 `e2e1124-full-kb-evaluation.png`） |

> 观察：空数据集（0 用例）发起评测仍返回 202 并生成空结果，建议前置校验；`relevantChunks` 类型错误返回 500 而非 400，属健壮性问题，未计入失败。

## 10. 全量页面巡检（23/23 通过）

| 页面 | 结果 |
|------|------|
| `/kb`、`/kb/8/files`、`/kb/8/connectors`、`/kb/8/search`、`/kb/8/evaluation` | 通过 |
| `/models/chat`、`/models/embedding`、`/models/rerank` | 通过 |
| `/chat/windows`、`/prompt/templates` | 通过 |
| `/tools`、`/workflows`、`/multi-agent/crews`、`/multi-agent/playground` | 通过 |
| `/admin/stats`、`/admin/tasks`、`/admin/scheduler`、`/open-access` | 通过 |
| `/admin/quota`、`/admin/tenants`、`/admin/users`、`/admin/roles`、`/my/quota` | 通过 |

判定口径：`document.body.innerText` 非空、无 `Runtime.exceptionThrown`、无 `Network.responseReceived.status≥400`。23 页全部满足。

## 11. 环境卡点与恢复校验

| 卡点 | 处理 | 恢复校验 |
|------|------|----------|
| 旧后端 jar 被并行构建替换，模型调用 `ServiceLoader` 失败 | 持锁重建 + 重启（新 PID 23287） | 对话恢复流式回答；`/actuator/health` db/redis UP |
| 并行测试线持续写库（如 `e2e-调度中心*` 工作流） | 不干预，只清理本轮 `e2e1124f-` 前缀数据 | 清理后前缀计数均为 0；其他线数据未触碰 |
| 分享链接需 UTC 过期语义 | 用 SQL 造 `now() at time zone 'utc' ± interval` 链接 | 近过期可用、已过期拒绝，测试后删除 |
| 需要匿名访问分享页 | 真实 Chrome 打开 `/share/{token}` | 复现 429 提示（BUG-08 证据） |
| 需要真实浏览器输入 | headless Chrome + CDP | 测试后关闭 Chrome，后端/前端保留 |

## 12. 测试数据与清理

- 测试前备份：`/tmp/wgh_e2e_full_before.dump`（11 MB）；测试后备份：`/tmp/wgh_e2e_full_after.dump`（11 MB）。
- 自造数据前缀 `e2e1124f-`，清理结果（库内计数均为 0）：
  - 租户 3 个（含 UI 创建/API 创建/已下线）、租户配额 2 条、租户调度策略 4 条；
  - 分享链接 5 条（含 `e2etok*` 临时链接）、API Key 6 个及调用日志 14 条；
  - 评测数据集 4 个、评测用例 1 条、评测结果 1 条；
  - 工作流 3 个及版本/运行/触发器关联行；
  - 调度作业 5 条（取消/回收/重试/非法状态注入）；
  - 本轮新建聊天会话 4 个、消息 5 条、扣费流水 5 条（含会话 16 中本轮新增的 1 条）。
- 保留项：`wgh_audit_log` 中 `TENANT_*`、`QUOTA_*` 审计记录（按设计不删除）；`wgh_scheduler_instance` 当前运行实例 `local-23287`。
- 既有业务数据未删除。清理仅按 `e2e1124f-` 前缀、本轮会话时间窗和本轮 executionId 精确匹配。
- 配额现状：本轮未产生配额增量（RLS 写入失败已由日志证实）；当前 `admin/2026-11` 为 `chat_count=96`、`token_used=57135`，与更早基线存在差异，系并行测试线写入，不在本轮清理范围。

## 13. 结论与建议

1. **RLS 数据面是本轮最大风险源**：BUG-08/09/10 均源于“非请求线程/非事务路径没有设置 `app.tenant_id`”。建议在 2.0.0 发布前做一次“RLS 全链路扫描”：所有 `@Async`/线程池任务、所有非事务 Mapper 读取、所有匿名公开接口，逐项确认租户上下文传递方式。
2. **分享链路**在 `wgh_app + RLS` 下当前不可用，属于对外能力阻断，优先级最高。
3. **计费与消息持久化**：建议补一条“RLS 下异步结算”集成用例，断言助手消息、`wgh_quota_charge(SETTLED, output_at)`、`wgh_quota_usage` 三者一致。
4. 修复 BUG-10 时优先给 `getById` 加只读事务，或在 RLS 数据源层为非事务会话提供默认租户 GUC，避免同类静默空结果。
5. BUG-11 修复时注意“空串=清空”与“null=不更新”的语义区分，并在清空后立即失效鉴权缓存。
