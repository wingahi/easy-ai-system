package com.wgh.rag.config;

/**
 * pgvector 扩展相关裸 JDBC SQL 的集中处。
 *
 * <p>扩展 DDL 与系统目录查询不属于业务表访问，且需在启动自检阶段直接执行，故保留在 Java 侧。</p>
 */
public final class PgVectorExtensionSql {

    /** 幂等创建 vector 扩展。 */
    public static final String CREATE_VECTOR_EXTENSION = "CREATE EXTENSION IF NOT EXISTS vector";

    /** 确认 vector 扩展已启用。 */
    public static final String SELECT_VECTOR_EXTENSION =
            "SELECT extname FROM pg_extension WHERE extname = 'vector'";

    private PgVectorExtensionSql() {
    }
}
