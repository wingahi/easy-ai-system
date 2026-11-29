package com.wgh.rag.data.tenant;

/**
 * 租户事务相关裸 JDBC SQL 的集中处。
 *
 * <p>两条语句都必须绑定在事务当前连接上，不能交给 MyBatis（连接由会话池随机分配）：
 * <ul>
 *   <li>{@link #SET_TENANT_GUC}：事务级 {@code app.tenant_id} 下发，{@code is_local=true} 随事务结束失效；</li>
 *   <li>{@link #statementTimeout(long)}：平台扫描的语句超时，{@code SET LOCAL} 仅作用于当前事务。</li>
 * </ul>
 */
public final class TenantJdbcSql {

    /** 事务级租户 GUC 下发（is_local=true，事务结束自动失效）。 */
    public static final String SET_TENANT_GUC = "SELECT set_config('app.tenant_id', ?, true)";

    private TenantJdbcSql() {
    }

    /** 平台扫描的语句超时（毫秒，调用方已保证为正数）。 */
    public static String statementTimeout(long millis) {
        return "SET LOCAL statement_timeout = " + millis;
    }

    /** 事务内切换数据库角色（角色名来自白名单，随事务结束自动还原）。 */
    public static String setLocalRole(String role) {
        return "SET LOCAL ROLE " + role;
    }
}
