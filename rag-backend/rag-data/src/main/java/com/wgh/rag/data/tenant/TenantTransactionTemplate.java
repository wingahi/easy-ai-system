package com.wgh.rag.data.tenant;

import com.wgh.rag.common.security.TenantContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/**
 * 租户事务模板。
 *
 * <p>用于在事务边界显式指定租户，覆盖异步审计、调用日志、作业执行等
 * 「TenantContext 可能已清理或未被传播」的链路。事务开始后由
 * {@link TenantAwareDataSourceTransactionManager} 下发 GUC。
 */
@Component
public class TenantTransactionTemplate {

    private final TransactionTemplate readWrite;
    private final TransactionTemplate readOnly;
    private final TransactionTemplate readWriteNew;
    private final TransactionTemplate readOnlyNew;

    public TenantTransactionTemplate(PlatformTransactionManager transactionManager) {
        this.readWrite = template(transactionManager, TransactionDefinition.PROPAGATION_REQUIRED, false);
        this.readOnly = template(transactionManager, TransactionDefinition.PROPAGATION_REQUIRED, true);
        this.readWriteNew = template(transactionManager, TransactionDefinition.PROPAGATION_REQUIRES_NEW, false);
        this.readOnlyNew = template(transactionManager, TransactionDefinition.PROPAGATION_REQUIRES_NEW, true);
    }

    private static TransactionTemplate template(PlatformTransactionManager transactionManager,
                                                int propagation, boolean readOnly) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(propagation);
        template.setReadOnly(readOnly);
        return template;
    }

    /** 当前上下文事务；无上下文时按默认租户执行。 */
    public <T> T execute(boolean readOnly, Supplier<T> action) {
        return execute(TenantContext.tenantIdOrDefault(), readOnly, action);
    }

    /**
     * 指定租户事务。
     *
     * <p>当前上下文租户一致时加入现有事务（共享 GUC）；目标租户不同且线程上已有事务时，
     * 原事务的 GUC 已在 begin 时固化为其它租户，直接加入会导致 MyBatis 租户条件与 RLS
     * {@code app.tenant_id} 不一致（读 0 行 / 写被拒），因此改用 REQUIRES_NEW 独立事务。</p>
     */
    public <T> T execute(String tenantId, boolean readOnly, Supplier<T> action) {
        TenantContext.Context current = TenantContext.get();
        if (tenantId == null || tenantId.isBlank()) {
            return select(readOnly, false).execute(status -> action.get());
        }
        if (current != null && tenantId.equals(current.tenantId())) {
            return select(readOnly, false).execute(status -> action.get());
        }
        boolean newTransaction = TransactionSynchronizationManager.isActualTransactionActive();
        return TenantContext.callWith(new TenantContext.Context(tenantId,
                        current == null ? null : current.userId(),
                        current == null ? null : current.username()),
                () -> select(readOnly, newTransaction).execute(status -> action.get()));
    }

    /** 独立新事务（REQUIRES_NEW），用于主流程失败也必须落库的写入。 */
    public void executeNew(String tenantId, Runnable action) {
        Supplier<Void> scoped = () -> readWriteNew.execute(status -> {
            action.run();
            return null;
        });
        if (tenantId == null || tenantId.isBlank()) {
            scoped.get();
            return;
        }
        TenantContext.callWith(new TenantContext.Context(tenantId, TenantContext.currentUserId(),
                TenantContext.currentUsername()), scoped);
    }

    /**
     * 独立新事务（REQUIRES_NEW）执行并返回结果。
     *
     * <p>用于事务提交回调（afterCommit）等「当前事务已提交但连接仍绑定在线程上」的场景：
     * 此时 REQUIRED 会加入已提交的旧连接，事务级 GUC 已失效，写 RLS 表会被拒绝；
     * REQUIRES_NEW 会挂起旧连接并重新下发 GUC。</p>
     */
    public <T> T executeNewTx(String tenantId, Supplier<T> action) {
        Supplier<T> scoped = () -> readWriteNew.execute(status -> action.get());
        if (tenantId == null || tenantId.isBlank()) {
            return scoped.get();
        }
        return TenantContext.callWith(new TenantContext.Context(tenantId, TenantContext.currentUserId(),
                TenantContext.currentUsername()), scoped);
    }

    private TransactionTemplate select(boolean readOnly, boolean newTransaction) {
        if (newTransaction) {
            return readOnly ? this.readOnlyNew : this.readWriteNew;
        }
        return readOnly ? this.readOnly : this.readWrite;
    }
}
