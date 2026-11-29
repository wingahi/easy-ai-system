package com.wgh.rag.quota.jdbc;

/**
 * 配额计数裸 JDBC SQL 的集中处。
 *
 * <p>首行插入必须与调用方处于同一事务连接，并用 SAVEPOINT 兜住唯一键冲突
 * （PostgreSQL 语句失败后事务进入 aborted，捕获异常后无法继续），因此保留在 Java 侧。</p>
 */
public final class QuotaJdbcSql {

    /**
     * 首行插入必须显式带 tenant_id：该语句走裸 JDBC，不经过 MyBatis 租户插件，
     * 而 wgh_quota_usage 启用了 RLS（WITH CHECK tenant_id = app.tenant_id），
     * 省略 tenant_id 会落到列默认值 'default'，非默认租户请求将被 RLS 拒绝并返回 5004。
     */
    public static final String INSERT_USAGE_ROW_IF_ABSENT =
            "INSERT INTO wgh_quota_usage (tenant_id, username, date_key, chat_count, token_used) "
                    + "VALUES (?, ?, ?, 0, 0)";

    private QuotaJdbcSql() {
    }
}
