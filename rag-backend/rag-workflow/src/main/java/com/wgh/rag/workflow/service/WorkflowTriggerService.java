package com.wgh.rag.workflow.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wgh.rag.common.exception.BusinessException;
import com.wgh.rag.common.result.ResultCode;
import com.wgh.rag.common.security.TenantContext;
import com.wgh.rag.data.tenant.PlatformScanTemplate;
import com.wgh.rag.data.tenant.TenantTransactionTemplate;
import com.wgh.rag.execution.api.ExecutionFacade;
import com.wgh.rag.execution.model.ExecutionHandle;
import com.wgh.rag.execution.model.ExecutionLane;
import com.wgh.rag.execution.model.ExecutionRequest;
import com.wgh.rag.workflow.entity.WorkflowRun;
import com.wgh.rag.workflow.entity.WorkflowTrigger;
import com.wgh.rag.workflow.job.WorkflowRunJobHandler;
import com.wgh.rag.workflow.mapper.WorkflowTriggerMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

/**
 * 工作流触发器服务 —— CRUD + CRON 动态调度 + Webhook 触发。
 *
 * 调度模型：triggerId → ScheduledFuture 注册表；启动时加载所有启用的 CRON 触发器，
 * 增删改/启停时增量刷新。触发后调用 WorkflowService.runHeadless 静默运行并更新统计。
 */
@Slf4j
@Service
public class WorkflowTriggerService {

    private final WorkflowTriggerMapper triggerMapper;
    private final WorkflowService workflowService;
    private final ThreadPoolTaskScheduler triggerScheduler;
    private final ObjectProvider<ExecutionFacade> executionFacadeProvider;
    private final TenantTransactionTemplate transactions;
    private final PlatformScanTemplate platformScan;

    /** triggerId → 已注册的调度任务 */
    private final Map<Long, ScheduledFuture<?>> scheduledTasks = new ConcurrentHashMap<>();

    public WorkflowTriggerService(WorkflowTriggerMapper triggerMapper,
                                  WorkflowService workflowService,
                                  @Qualifier("workflowTriggerScheduler") ThreadPoolTaskScheduler triggerScheduler,
                                  ObjectProvider<ExecutionFacade> executionFacadeProvider,
                                  TenantTransactionTemplate transactions,
                                  PlatformScanTemplate platformScan) {
        this.triggerMapper = triggerMapper;
        this.workflowService = workflowService;
        this.triggerScheduler = triggerScheduler;
        this.executionFacadeProvider = executionFacadeProvider;
        this.transactions = transactions;
        this.platformScan = platformScan;
    }

    /** 启动时按租户加载所有启用的 CRON 触发器。 */
    @PostConstruct
    public void init() {
        try {
            // 触发器表已开启 RLS，平台线程无租户上下文时直接查询会返回 0 行；按租户逐个加载。
            platformScan.scan(false, null, tenantId -> {
                List<WorkflowTrigger> triggers = transactions.execute(tenantId, true,
                        () -> triggerMapper.selectList(new LambdaQueryWrapper<WorkflowTrigger>()
                                .eq(WorkflowTrigger::getTriggerType, "CRON")
                                .eq(WorkflowTrigger::getStatus, 1)));
                triggers.forEach(t -> schedule(t, tenantId));
                log.info("租户 {} 工作流定时触发器加载完成，共 {} 个", tenantId, triggers.size());
                return new PlatformScanTemplate.TenantCounters(triggers.size(), 0);
            });
        } catch (Exception e) {
            log.error("工作流定时触发器加载失败", e);
        }
    }

    @PreDestroy
    public void destroy() {
        scheduledTasks.values().forEach(f -> f.cancel(false));
    }

    // ==================== CRUD ====================

    @Transactional(readOnly = true)
    public List<WorkflowTrigger> listByWorkflow(Long workflowId) {
        return triggerMapper.selectList(new LambdaQueryWrapper<WorkflowTrigger>()
                .eq(WorkflowTrigger::getWorkflowId, workflowId)
                .orderByDesc(WorkflowTrigger::getId));
    }

    @Transactional
    public WorkflowTrigger create(Long workflowId, WorkflowTrigger payload) {
        workflowService.getById(workflowId);
        payload.setId(null);
        payload.setWorkflowId(workflowId);
        payload.setStatus(payload.getStatus() != null ? payload.getStatus() : 1);
        payload.setFireCount(0);
        normalizeAndValidate(payload);
        triggerMapper.insert(payload);
        schedule(payload);
        return payload;
    }

    @Transactional
    public WorkflowTrigger update(Long triggerId, WorkflowTrigger payload) {
        WorkflowTrigger existing = getById(triggerId);
        if (payload.getTriggerType() != null) existing.setTriggerType(payload.getTriggerType());
        if (payload.getCronExpression() != null) existing.setCronExpression(payload.getCronExpression());
        if (payload.getInputText() != null) existing.setInputText(payload.getInputText());
        if (payload.getStatus() != null) existing.setStatus(payload.getStatus());
        normalizeAndValidate(existing);
        existing.setUpdateTime(LocalDateTime.now());
        triggerMapper.updateById(existing);
        schedule(existing);
        return existing;
    }

    @Transactional
    public void setStatus(Long triggerId, int status) {
        WorkflowTrigger t = getById(triggerId);
        t.setStatus(status);
        t.setUpdateTime(LocalDateTime.now());
        triggerMapper.updateById(t);
        if (status == 1) schedule(t);
        else cancelSchedule(triggerId);
    }

    @Transactional
    public void delete(Long triggerId) {
        cancelSchedule(triggerId);
        triggerMapper.deleteById(triggerId);
    }

    @Transactional(readOnly = true)
    public WorkflowTrigger getById(Long triggerId) {
        WorkflowTrigger t = triggerMapper.selectById(triggerId);
        if (t == null) throw new BusinessException(ResultCode.RESOURCE_NOT_FOUND, "触发器不存在");
        return t;
    }

    // ==================== 触发 ====================

    /** Webhook 触发（公网入口，凭 token 调用；触发记录按 token 所属租户解析）。 */
    public WorkflowRun fireWebhook(String token, String inputOverride) {
        TenantTrigger tt = findWebhookTrigger(token);
        if (tt == null) throw new BusinessException(ResultCode.RESOURCE_NOT_FOUND, "Webhook 不存在");
        if (tt.trigger().getStatus() == null || tt.trigger().getStatus() != 1) {
            throw new BusinessException("触发器已停用");
        }
        return runInTenant(tt.tenantId(), () -> fire(tt.trigger(), inputOverride));
    }

    /**
     * 按 token 跨租户定位 Webhook 触发器：webhook_trigger 已开启 RLS，必须在每个租户的短事务内查询。
     * 命中后立即停止扫描。
     */
    private TenantTrigger findWebhookTrigger(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        java.util.concurrent.atomic.AtomicReference<TenantTrigger> found = new java.util.concurrent.atomic.AtomicReference<>();
        platformScan.scan(false, () -> found.get() != null, tenantId -> {
            WorkflowTrigger t = transactions.execute(tenantId, true,
                    () -> triggerMapper.selectOne(new LambdaQueryWrapper<WorkflowTrigger>()
                            .eq(WorkflowTrigger::getWebhookToken, token)
                            .eq(WorkflowTrigger::getTriggerType, "WEBHOOK")
                            .last("LIMIT 1")));
            if (t != null) {
                found.set(new TenantTrigger(tenantId, t));
            }
            return new PlatformScanTemplate.TenantCounters(1, 0);
        });
        return found.get();
    }

    /** 执行触发：静默运行工作流并更新触发统计。 */
    private WorkflowRun fire(WorkflowTrigger t, String inputOverride) {
        String input = inputOverride != null ? inputOverride
                : (t.getInputText() == null ? "" : t.getInputText());
        WorkflowRun run = workflowService.runHeadless(t.getWorkflowId(), input);

        t.setLastFireTime(LocalDateTime.now());
        t.setFireCount(t.getFireCount() == null ? 1 : t.getFireCount() + 1);
        transactions.execute(false, () -> {
            triggerMapper.updateById(t);
            return null;
        });
        log.info("工作流触发成功 triggerId={} type={} runId={}", t.getId(), t.getTriggerType(), run.getId());
        return run;
    }

    // ==================== 调度 ====================

    /** 注册/刷新 CRON 调度（非 CRON 或停用则仅取消旧任务）。 */
    private void schedule(WorkflowTrigger t) {
        schedule(t, TenantContext.tenantIdOrDefault());
    }

    private void schedule(WorkflowTrigger t, String tenantId) {
        cancelSchedule(t.getId());
        if (!"CRON".equals(t.getTriggerType()) || t.getStatus() == null || t.getStatus() != 1) {
            return;
        }
        try {
            // 调度线程没有请求上下文，触发时显式恢复触发器所属租户，保证 RLS 读写可用。
            ScheduledFuture<?> future = triggerScheduler.schedule(
                    () -> runInTenant(tenantId, () -> fireSafely(t.getId())),
                    new CronTrigger(t.getCronExpression()));
            if (future != null) {
                scheduledTasks.put(t.getId(), future);
            }
            log.info("注册定时触发器 tenantId={} triggerId={} cron={}", tenantId, t.getId(), t.getCronExpression());
        } catch (Exception e) {
            log.error("注册定时触发器失败 triggerId={}", t.getId(), e);
        }
    }

    private void cancelSchedule(Long triggerId) {
        ScheduledFuture<?> future = scheduledTasks.remove(triggerId);
        if (future != null) {
            future.cancel(false);
        }
    }

    /** 定时任务入口：重新读取最新状态，避免使用过期快照。 */
    private void fireSafely(Long triggerId) {
        try {
            // 触发器表受 RLS 保护，读取也必须走租户事务。
            WorkflowTrigger t = transactions.execute(true, () -> triggerMapper.selectById(triggerId));
            if (t == null || t.getStatus() == null || t.getStatus() != 1) {
                return;
            }
            ExecutionFacade facade = executionFacadeProvider.getIfAvailable();
            if (facade == null) {
                // 调度中心尚未装配（过渡期）：保持既有行为，避免定时触发静默失效
                fire(t, null);
                return;
            }
            submitBackground(facade, t);
        } catch (Exception e) {
            log.error("定时触发工作流失败 triggerId={}", triggerId, e);
        }
    }

    /**
     * 提交后台作业（BACKGROUND lane），由调度层负责领取、租约与重试。
     *
     * <p>幂等键按「触发器 + 秒级 slot」生成：多副本在同一秒触发时只会留下一条作业记录。
     */
    private void submitBackground(ExecutionFacade facade, WorkflowTrigger t) {
        String input = t.getInputText() == null ? "" : t.getInputText();
        String bizKey = "workflow-trigger:" + t.getId() + ":"
                + Instant.now().truncatedTo(ChronoUnit.SECONDS).getEpochSecond();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(WorkflowRunJobHandler.PAYLOAD_WORKFLOW_ID, String.valueOf(t.getWorkflowId()));
        payload.put(WorkflowRunJobHandler.PAYLOAD_INPUT, input);
        payload.put(WorkflowRunJobHandler.PAYLOAD_TRIGGER_ID, String.valueOf(t.getId()));
        ExecutionRequest request = ExecutionRequest.builder(WorkflowRunJobHandler.JOB_TYPE, ExecutionLane.BACKGROUND)
                .tenant(TenantContext.tenantIdOrDefault())
                .bizKey(bizKey)
                .payload(payload)
                .build();
        ExecutionHandle handle = facade.submit(request);
        t.setLastFireTime(LocalDateTime.now());
        t.setFireCount(t.getFireCount() == null ? 1 : t.getFireCount() + 1);
        transactions.execute(false, () -> {
            triggerMapper.updateById(t);
            return null;
        });
        log.info("工作流定时触发已提交后台作业 triggerId={} executionId={}", t.getId(), handle.executionId());
    }

    /** 在指定租户上下文中执行（调度线程/公网入口没有请求上下文）。 */
    private <T> T runInTenant(String tenantId, java.util.function.Supplier<T> action) {
        TenantContext.Context ctx = new TenantContext.Context(tenantId, null, null);
        return TenantContext.callWith(ctx, action);
    }

    private void runInTenant(String tenantId, Runnable action) {
        runInTenant(tenantId, () -> {
            action.run();
            return null;
        });
    }

    private record TenantTrigger(String tenantId, WorkflowTrigger trigger) {
    }

    /** 类型规范化与字段校验。 */
    private void normalizeAndValidate(WorkflowTrigger t) {
        if (t.getTriggerType() == null ||
                (!"CRON".equals(t.getTriggerType()) && !"WEBHOOK".equals(t.getTriggerType()))) {
            throw new BusinessException("触发类型仅支持 CRON / WEBHOOK");
        }
        if ("CRON".equals(t.getTriggerType())) {
            if (t.getCronExpression() == null || t.getCronExpression().isBlank()) {
                throw new BusinessException("CRON 触发器必须填写 cron 表达式");
            }
            if (!CronExpression.isValidExpression(t.getCronExpression())) {
                throw new BusinessException("cron 表达式非法（6 段：秒 分 时 日 月 周）");
            }
            t.setWebhookToken(null);
        } else {
            if (t.getWebhookToken() == null || t.getWebhookToken().isBlank()) {
                t.setWebhookToken(UUID.randomUUID().toString().replace("-", ""));
            }
            t.setCronExpression(null);
        }
    }
}
