package com.wgh.rag.controller.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wgh.rag.agentmulti.constant.MultiAgentConstants;
import com.wgh.rag.agentmulti.constant.MultiAgentEvents;
import com.wgh.rag.agentmulti.dto.AgentInstance;
import com.wgh.rag.agentmulti.dto.RunCreateRequest;
import com.wgh.rag.agentmulti.entity.MultiAgentCrew;
import com.wgh.rag.agentmulti.entity.MultiAgentRun;
import com.wgh.rag.agentmulti.entity.MultiAgentStep;
import com.wgh.rag.agentmulti.mapper.MultiAgentCrewMapper;
import com.wgh.rag.agentmulti.mapper.MultiAgentStepMapper;
import com.wgh.rag.agentmulti.runtime.MultiAgentRuntime;
import com.wgh.rag.agentmulti.service.MultiAgentService;
import com.wgh.rag.agentmulti.support.AgentEventStream;
import com.wgh.rag.agentmulti.support.SseAgentEventStream;
import com.wgh.rag.auth.constant.AuthConstants;
import com.wgh.rag.common.exception.BusinessException;
import com.wgh.rag.common.result.Result;
import com.wgh.rag.common.result.ResultCode;
import com.wgh.rag.common.security.RequiresPermission;
import com.wgh.rag.common.security.SecurityUtils;
import com.wgh.rag.common.security.TenantContext;
import com.wgh.rag.data.scope.DataScopeContext;
import com.wgh.rag.execution.api.ExecutionFacade;
import com.wgh.rag.execution.event.ExecutionEventTypes;
import com.wgh.rag.execution.model.ExecutionHandle;
import com.wgh.rag.execution.model.ExecutionLane;
import com.wgh.rag.execution.model.ExecutionRequest;
import com.wgh.rag.log.annotation.Audit;
import com.wgh.rag.scheduler.entity.ExecutionJob;
import com.wgh.rag.scheduler.job.JobStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 多 Agent 协作 REST API —— 运行控制（创建/查询/恢复/取消） + Crew CRUD。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent-multi")
@RequiredArgsConstructor
public class MultiAgentController {

    private final MultiAgentRuntime runtime;
    private final MultiAgentService service;
    private final MultiAgentStepMapper stepMapper;
    private final MultiAgentCrewMapper crewMapper;
    private final ObjectMapper objectMapper;
    /** 统一受管执行器（MDC/异常/有界队列由 Bean 统一处理） */
    private final AsyncTaskExecutor ragAsyncExecutor;
    /** 调度中心（启用时改为后台作业 + 事件 attach） */
    private final ObjectProvider<ExecutionFacade> executionFacadeProvider;
    private final ObjectProvider<JobStore> jobStoreProvider;

    // ==================== Run API ====================

    /** 创建多 Agent 运行并返回 runId（SSE 需另开 /runs/{runId}/stream 或由前端自行订阅） */
    @PostMapping("/runs")
    @RequiresPermission(AuthConstants.PERM_AGENT_USE)
    @Audit(action = "MULTI_AGENT_RUN_CREATE", resourceType = "MULTI_AGENT_RUN")
    public Result<Map<String, Object>> createRun(@RequestBody Map<String, Object> body) {
        // Controller 只做参数解析，装配逻辑在 MultiAgentService.createRun
        RunCreateRequest req = new RunCreateRequest();
        req.setRunId(runtime.newRunId());
        req.setSessionId(body.get("sessionId") != null ? parseLong(String.valueOf(body.get("sessionId"))) : null);
        req.setChatWindowId(body.get("chatWindowId") != null ? parseLong(String.valueOf(body.get("chatWindowId"))) : null);
        req.setExecutionMode(String.valueOf(body.getOrDefault("executionMode", "CREW_SEQUENTIAL")));
        req.setCrewId(body.get("crewId") != null ? parseLong(String.valueOf(body.get("crewId"))) : null);
        String input = body.get("input") != null ? String.valueOf(body.get("input")) : "";
        req.setInput(input);
        req.setUserGoal(body.get("userGoal") != null ? String.valueOf(body.get("userGoal")) : input);
        req.setAgentsJson(body.get("agentsJson") != null
                ? (body.get("agentsJson") instanceof String s ? s : toJson(body.get("agentsJson")))
                : null);
        req.setCrewConfigJson(body.get("crewConfigJson") != null
                ? (body.get("crewConfigJson") instanceof String s ? s : toJson(body.get("crewConfigJson")))
                : null);
        req.setMaxRounds(body.get("maxRounds") != null ? ((Number) body.get("maxRounds")).intValue() : null);
        req.setDynamicRouterModelId(body.get("dynamicRouterModelId") != null
                ? parseLong(String.valueOf(body.get("dynamicRouterModelId"))) : null);
        req.setDynamicRouterPrompt(body.get("dynamicRouterPrompt") != null
                ? String.valueOf(body.get("dynamicRouterPrompt")) : null);
        req.setTerminationCriteria(body.get("terminationCriteria") != null
                ? String.valueOf(body.get("terminationCriteria")) : null);
        req.setSummarizerAgentId(body.get("summarizerAgentId") != null
                ? String.valueOf(body.get("summarizerAgentId")) : null);

        MultiAgentRun run = service.createRun(req);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("runId", run.getRunId());
        resp.put("status", run.getStatus());
        return Result.success(resp);
    }

    /** 启动执行（SSE）—— 调度中心启用时提交后台作业并 attach 事件；否则沿用请求线程异步执行。 */
    @GetMapping("/runs/{runId}/stream")
    @RequiresPermission(AuthConstants.PERM_AGENT_USE)
    public SseEmitter streamRun(@PathVariable String runId) {
        assertRunAccessible(runId);
        ExecutionFacade facade = executionFacadeProvider.getIfAvailable();
        JobStore jobStore = jobStoreProvider.getIfAvailable();
        if (facade == null || jobStore == null) {
            return streamRunLegacy(runId);
        }
        String bizKey = MultiAgentRunJobHandler.BIZ_KEY_PREFIX + runId;
        ExecutionJob existing = jobStore.findByBizKey(MultiAgentRunJobHandler.JOB_TYPE, bizKey).orElse(null);
        String executionId;
        if (existing != null) {
            executionId = existing.getExecutionId();
        } else {
            ExecutionHandle handle = facade.submit(ExecutionRequest
                    .builder(MultiAgentRunJobHandler.JOB_TYPE, ExecutionLane.BACKGROUND)
                    .tenant(TenantContext.tenantIdOrDefault())
                    .owner(SecurityUtils.currentUsername())
                    .bizKey(bizKey)
                    .payload(Map.of(MultiAgentRunJobHandler.KEY_RUN_ID, runId))
                    .build());
            executionId = handle.executionId();
        }
        return attachRunEvents(runId, executionId);
    }

    private SseEmitter streamRunLegacy(String runId) {
        SseEmitter emitter = new SseEmitter(10 * 60 * 1000L); // 10 min
        emitter.onCompletion(() -> log.info("SSE runId={} completed", runId));
        emitter.onTimeout(() -> log.warn("SSE runId={} timeout", runId));
        emitter.onError(e -> log.warn("SSE runId={} error: {}", runId, e.getMessage()));

        ragAsyncExecutor.execute(() -> {
            try {
                runtime.execute(runId, new SseAgentEventStream(emitter, objectMapper));
                emitter.complete();
            } catch (Exception e) {
                log.error("runId={} 执行异常", runId, e);
                emitter.completeWithError(e);
            }
        });

        return emitter;
    }

    /** 查询 Run 状态 */
    @GetMapping("/runs/{runId}/state")
    @RequiresPermission(AuthConstants.PERM_AGENT_USE)
    public Result<Map<String, Object>> getRunState(@PathVariable String runId) {
        assertRunAccessible(runId);
        return Result.success(runtime.getRunState(runId));
    }

    /** HITL 恢复（SSE）：确认状态推进与扣费同事务，续跑在本事务提交后异步执行。 */
    @PostMapping("/runs/{runId}/hitl-confirm")
    @RequiresPermission(AuthConstants.PERM_AGENT_USE)
    @Audit(action = "MULTI_AGENT_RUN_HITL_CONFIRM", resourceType = "MULTI_AGENT_RUN")
    public SseEmitter hitlConfirm(@PathVariable String runId,
                                   @RequestBody(required = false) Map<String, Object> body) {
        String userInput = body != null && body.get("userInput") != null
                ? String.valueOf(body.get("userInput")) : "";

        SseEmitter emitter = new SseEmitter(10 * 60 * 1000L);
        emitter.onCompletion(() -> log.info("SSE resume runId={} completed", runId));

        // 保留既有「非暂停态」SSE 错误协议；额度/计费异常直接上抛，沿用普通对话错误码
        MultiAgentRun run = runtime.loadRun(runId);
        if (run == null) {
            runtime.sendSseError(new SseAgentEventStream(emitter, objectMapper), runId, "Run 不存在");
            emitter.complete();
            return emitter;
        }
        assertRunOwned(run);
        if (!MultiAgentConstants.STATUS_PAUSED.equals(run.getStatus())) {
            runtime.sendSseError(new SseAgentEventStream(emitter, objectMapper), runId, "Run 非 PAUSED 状态");
            emitter.complete();
            return emitter;
        }

        ExecutionFacade facade = executionFacadeProvider.getIfAvailable();
        if (facade != null) {
            ExecutionHandle handle = facade.submit(ExecutionRequest
                    .builder(MultiAgentHitlJobHandler.JOB_TYPE, ExecutionLane.BACKGROUND)
                    .tenant(TenantContext.tenantIdOrDefault())
                    .owner(SecurityUtils.currentUsername())
                    .payload(Map.of(MultiAgentHitlJobHandler.KEY_RUN_ID, runId,
                            MultiAgentHitlJobHandler.KEY_USER_INPUT, userInput))
                    .build());
            return attachRunEvents(runId, handle.executionId());
        }

        AgentEventStream legacyStream = new SseAgentEventStream(emitter, objectMapper);
        MultiAgentRuntime.HitlResumeClaim claim = runtime.prepareHitlResume(runId);
        runtime.bindOutputObserver(legacyStream, claim.billing()::markOutput);

        try {
            ragAsyncExecutor.execute(() -> {
                try {
                    runtime.resumeFromHitl(runId, userInput, legacyStream, claim);
                    emitter.complete();
                } catch (Exception e) {
                    log.error("runId={} resume 异常", runId, e);
                    emitter.completeWithError(e);
                } finally {
                    runtime.unbindOutputObserver(legacyStream);
                    MultiAgentRun latest = runtime.loadRun(runId);
                    if (latest != null && MultiAgentConstants.STATUS_PAUSED.equals(latest.getStatus())) {
                        // 再次停在 HITL 不算失败：保持未结算，等下一次续跑复用
                        claim.billing().finishOnPause();
                    } else {
                        claim.billing().finish();
                    }
                }
            });
        } catch (TaskRejectedException e) {
            runtime.unbindOutputObserver(legacyStream);
            // 任务未提交成功，续跑不会发生：立即退款
            claim.billing().finish();
            throw e;
        }

        return emitter;
    }

    /** 取消 Run */
    @PostMapping("/runs/{runId}/cancel")
    @RequiresPermission(AuthConstants.PERM_AGENT_USE)
    @Audit(action = "MULTI_AGENT_RUN_CANCEL", resourceType = "MULTI_AGENT_RUN")
    public Result<Void> cancelRun(@PathVariable String runId) {
        assertRunAccessible(runId);
        runtime.cancelRun(runId);
        return Result.success(null);
    }

    /** 查询 Run 的 Steps 列表 */
    @GetMapping("/runs/{runId}/steps")
    @RequiresPermission(AuthConstants.PERM_AGENT_USE)
    @Transactional(readOnly = true)
    public Result<List<MultiAgentStep>> listSteps(@PathVariable String runId) {
        assertRunAccessible(runId);
        List<MultiAgentStep> steps = stepMapper.selectList(
                new LambdaQueryWrapper<MultiAgentStep>()
                        .eq(MultiAgentStep::getRunId, runId)
                        .orderByAsc(MultiAgentStep::getStepIndex));
        return Result.success(steps);
    }

    // ==================== Crew API ====================

    @GetMapping("/crews")
    @RequiresPermission(AuthConstants.PERM_AGENT_MANAGE)
    @Transactional(readOnly = true)
    public Result<List<MultiAgentCrew>> listCrews() {
        List<MultiAgentCrew> crews = crewMapper.selectList(
                new LambdaQueryWrapper<MultiAgentCrew>()
                        .orderByDesc(MultiAgentCrew::getCreateTime));
        return Result.success(crews);
    }

    @GetMapping("/crews/{id}")
    @RequiresPermission(AuthConstants.PERM_AGENT_MANAGE)
    @Transactional(readOnly = true)
    public Result<MultiAgentCrew> getCrew(@PathVariable Long id) {
        return Result.success(crewMapper.selectById(id));
    }

    @PostMapping("/crews")
    @RequiresPermission(AuthConstants.PERM_AGENT_MANAGE)
    @Audit(action = "MULTI_AGENT_CREW_CREATE", resourceType = "MULTI_AGENT_CREW")
    @Transactional(rollbackFor = Exception.class)
    public Result<MultiAgentCrew> createCrew(@RequestBody MultiAgentCrew crew) {
        crew.setStatus(crew.getStatus() != null ? crew.getStatus() : 1);
        crewMapper.insert(crew);
        return Result.success(crew);
    }

    @PutMapping("/crews/{id}")
    @RequiresPermission(AuthConstants.PERM_AGENT_MANAGE)
    @Audit(action = "MULTI_AGENT_CREW_UPDATE", resourceType = "MULTI_AGENT_CREW")
    @Transactional(rollbackFor = Exception.class)
    public Result<MultiAgentCrew> updateCrew(@PathVariable Long id, @RequestBody MultiAgentCrew crew) {
        crew.setId(id);
        crewMapper.updateById(crew);
        return Result.success(crew);
    }

    @DeleteMapping("/crews/{id}")
    @RequiresPermission(AuthConstants.PERM_AGENT_MANAGE)
    @Audit(action = "MULTI_AGENT_CREW_DELETE", resourceType = "MULTI_AGENT_CREW")
    @Transactional(rollbackFor = Exception.class)
    public Result<Void> deleteCrew(@PathVariable Long id) {
        crewMapper.deleteById(id);
        return Result.success(null);
    }

    /** 校验 Crew 的 agentsJson / graphJson 合法性 */
    @PostMapping("/crews/{id}/validate")
    @RequiresPermission(AuthConstants.PERM_AGENT_MANAGE)
    @Transactional(readOnly = true)
    public Result<Map<String, Object>> validateCrew(@PathVariable Long id) {
        MultiAgentCrew crew = crewMapper.selectById(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("valid", true);
        List<String> errors = new ArrayList<>();

        if (crew == null) {
            errors.add("Crew 不存在");
        } else {
            // agentsJson 必须能解析成 List<AgentInstance>
            if (crew.getAgentsJson() != null && !crew.getAgentsJson().isBlank()) {
                try {
                    List<AgentInstance> agents = objectMapper.readValue(
                            crew.getAgentsJson(), new TypeReference<>() {});
                    if (agents.isEmpty()) errors.add("agentsJson 为空");
                    else {
                        Set<String> ids = new HashSet<>();
                        for (AgentInstance a : agents) {
                            if (a.getAgentId() == null || a.getAgentId().isBlank()) errors.add("agentId 为空");
                            if (!ids.add(a.getAgentId())) errors.add("agentId 重复：" + a.getAgentId());
                        }
                    }
                } catch (Exception e) {
                    errors.add("agentsJson 解析失败：" + e.getMessage());
                }
            }
            // graphJson 必须能解析成 DAGGraph
            if (crew.getGraphJson() != null && !crew.getGraphJson().isBlank()) {
                try {
                    objectMapper.readValue(crew.getGraphJson(),
                            com.wgh.rag.agentmulti.dto.DAGGraph.class);
                } catch (Exception e) {
                    errors.add("graphJson 解析失败：" + e.getMessage());
                }
            }
        }

        if (!errors.isEmpty()) result.put("valid", false);
        result.put("errors", errors);
        return Result.success(result);
    }

    // ==================== 工具方法 ====================

    /**
     * 运行态归属校验：Run 不存在或不属于当前用户时按不存在处理（404），避免枚举 runId。
     * <p>存量 create_by 为空/为 system 的运行仅管理员可访问。</p>
     */
    /**
     * 把后台执行事件桥接为原有多 Agent SSE 协议。
     *
     * <p>事件来自 {@code wgh_execution_event}（跨副本/断线重放）；收到终态生命周期事件后关闭连接。
     */
    private SseEmitter attachRunEvents(String runId, String executionId) {
        ExecutionFacade facade = executionFacadeProvider.getIfAvailable();
        if (facade == null) {
            throw new BusinessException(ResultCode.FAIL, "调度中心未启用");
        }
        SseEmitter emitter = new SseEmitter(10 * 60 * 1000L);
        SseAgentEventStream stream = new SseAgentEventStream(emitter, objectMapper);
        AtomicReference<AutoCloseable> handle = new AtomicReference<>();
        AtomicBoolean closed = new AtomicBoolean();
        Runnable cleanup = () -> {
            if (closed.compareAndSet(false, true)) {
                AutoCloseable attached = handle.get();
                if (attached != null) {
                    try {
                        attached.close();
                    } catch (Exception ignored) {
                        // 已关闭
                    }
                }
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(error -> cleanup.run());

        handle.set(facade.attach(executionId, 0, event -> {
            if (closed.get()) {
                return;
            }
            String type = event.type();
            if (ExecutionEventTypes.FAILED.equals(type)) {
                Object message = event.payload() == null ? null : event.payload().get("errorMessage");
                stream.sendEvent(MultiAgentEvents.MULTI_AGENT_ERROR, Map.of(
                        "runId", runId,
                        "error", message == null ? "执行失败" : String.valueOf(message)));
                cleanup.run();
                stream.complete();
                return;
            }
            if (ExecutionEventTypes.COMPLETED.equals(type) || ExecutionEventTypes.CANCELLED.equals(type)) {
                cleanup.run();
                stream.complete();
                return;
            }
            if (ExecutionEventTypes.STARTED.equals(type) || ExecutionEventTypes.HEARTBEAT.equals(type)) {
                return;
            }
            if (type != null && type.startsWith("execution.")) {
                return;
            }
            stream.sendEvent(type, event.payload() == null ? Map.of() : event.payload());
        }));

        JobStore jobStore = jobStoreProvider.getIfAvailable();
        ExecutionJob job = jobStore == null ? null : jobStore.find(executionId).orElse(null);
        if (job != null && job.getStatus() != null && job.getStatus().isTerminal()) {
            emitter.complete();
        }
        return emitter;
    }

    private void assertRunAccessible(String runId) {
        MultiAgentRun run = runtime.loadRun(runId);
        if (run == null) {
            throw new BusinessException(ResultCode.RESOURCE_NOT_FOUND, "Run 不存在");
        }
        assertRunOwned(run);
    }

    private void assertRunOwned(MultiAgentRun run) {
        DataScopeContext.Scope user = DataScopeContext.resolveUser();
        if (user == null || user.admin() || user.username().equals(run.getCreateBy())) {
            return;
        }
        throw new BusinessException(ResultCode.RESOURCE_NOT_FOUND, "Run 不存在");
    }

    private Long parseLong(String s) {
        if (s == null || s.isBlank()) return null;
        try { return Long.parseLong(s.trim()); }
        catch (NumberFormatException e) { return null; }
    }

    private String toJson(Object v) {
        try { return objectMapper.writeValueAsString(v); }
        catch (Exception e) { return "{}"; }
    }
}
