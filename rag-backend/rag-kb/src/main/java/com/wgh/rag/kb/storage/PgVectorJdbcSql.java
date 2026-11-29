package com.wgh.rag.kb.storage;

import com.wgh.rag.kb.port.KeywordFilter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * pgvector 相关裸 JDBC SQL 的集中处。
 *
 * <p>这些语句刻意不放进 MyBatis XML：向量表名由运行期生成（{@code wgh_kb_*}），
 * 查询列与过滤条件随元数据动态拼装，DDL 带运行期维度/索引参数，advisory lock 必须绑定
 * 同一条物理连接。集中在本类便于审计与检索，调用方只负责执行与结果映射。</p>
 *
 * <p>安全前提：所有接收 {@code tableName} 的方法都要求调用方先用
 * {@code ^[a-zA-Z0-9_]+$} 白名单校验（表名由系统生成）。</p>
 */
public final class PgVectorJdbcSql {

    /** 会话级 advisory lock：与释放必须落在同一条物理连接上。 */
    public static final String TRY_ADVISORY_LOCK = "SELECT pg_try_advisory_lock(?)";

    /** 会话级 advisory lock 释放：与获取必须落在同一条物理连接上。 */
    public static final String ADVISORY_UNLOCK = "SELECT pg_advisory_unlock(?)";

    /** pg_trgm 扩展（关键词路惰性创建，幂等）。 */
    public static final String CREATE_TRGM_EXTENSION = "CREATE EXTENSION IF NOT EXISTS pg_trgm";

    /** metadata 过滤键白名单（键会拼进 SQL，必须杜绝注入）。 */
    private static final Pattern METADATA_KEY_PATTERN = Pattern.compile("^[a-zA-Z0-9_]+$");

    private PgVectorJdbcSql() {
    }

    /** 动态拼装后的 SQL 与按占位符顺序排列的参数。 */
    public record SqlWithParams(String sql, List<Object> params) {
    }

    // ===== 表结构 / 生命周期 =====

    public static String dropTable(String tableName) {
        return "DROP TABLE IF EXISTS " + tableName;
    }

    public static String tableExists(String tableName) {
        return "SELECT 1 FROM information_schema.tables WHERE table_schema='public' AND table_name='"
                + tableName + "'";
    }

    public static String selectVectorDimensions(String tableName) {
        return "SELECT vector_dims(embedding) FROM " + tableName + " LIMIT 1";
    }

    public static String selectEmbeddingAttTypmod(String tableName) {
        return "SELECT atttypmod FROM pg_attribute WHERE attrelid = to_regclass('" + tableName
                + "') AND attname = 'embedding'";
    }

    public static String createHnswIndex(String tableName, int m, int efConstruction) {
        return "CREATE INDEX IF NOT EXISTS " + hnswIndexName(tableName)
                + " ON " + tableName
                + " USING hnsw (embedding vector_cosine_ops)"
                + " WITH (m = " + m + ", ef_construction = " + efConstruction + ")";
    }

    /** 索引名保持 <=63 字节（PostgreSQL 标识符上限），与 schema.sql 补建脚本保持一致 */
    static String hnswIndexName(String tableName) {
        return tableName + "_hnsw_idx";
    }

    public static String createTrgmIndex(String tableName, String indexSuffix) {
        return "CREATE INDEX IF NOT EXISTS " + tableName + indexSuffix
                + " ON " + tableName + " USING GIN (text gin_trgm_ops)";
    }

    public static String dropTrgmIndex(String tableName, String indexSuffix) {
        return "DROP INDEX IF EXISTS " + tableName + indexSuffix;
    }

    // ===== 向量读写 =====

    public static String deleteByFileId(String tableName) {
        return "DELETE FROM " + tableName + " WHERE metadata->>'fileId' = ?";
    }

    public static String deleteByEmbeddingId(String tableName) {
        return "DELETE FROM " + tableName + " WHERE embedding_id = ?::uuid";
    }

    public static String selectContentHashes(String tableName) {
        return "SELECT DISTINCT metadata->>'contentHash' AS h FROM " + tableName
                + " WHERE metadata ? 'contentHash'";
    }

    public static String countVectors(String tableName) {
        return "SELECT count(*) FROM " + tableName;
    }

    /** 按 embedding_id 游标分页扫描；{@code hasCursor=false} 时不带游标谓词。 */
    public static String scan(String tableName, boolean hasCursor) {
        return "SELECT embedding_id, text, metadata FROM " + tableName
                + (hasCursor ? " WHERE embedding_id > ?::uuid" : "")
                + " ORDER BY embedding_id LIMIT ?";
    }

    // ===== 关键词检索（pg_trgm） =====

    /**
     * 关键词召回：word_similarity(query, text) 降序取 topN。
     *
     * <p>不能用 similarity(text, query)：长 chunk 对短 query 的相似度被分母稀释，
     * 低于默认阈值导致关键词路恒为空。word_similarity 专为「短 query vs 长文本」设计。</p>
     */
    public static SqlWithParams keywordSearch(String tableName, String query, int topN,
                                              double threshold, KeywordFilter filter) {
        StringBuilder sql = new StringBuilder("SELECT embedding_id, text, metadata, word_similarity(?, text) AS score ")
                .append("FROM ").append(tableName)
                .append(" WHERE word_similarity(?, text) >= ?");
        List<Object> params = new ArrayList<>();
        params.add(query);
        params.add(query);
        params.add(threshold);
        appendMetadataFilter(sql, params, filter);
        sql.append(" ORDER BY score DESC LIMIT ?");
        params.add(topN);
        return new SqlWithParams(sql.toString(), params);
    }

    /** 过滤条件翻译为 metadata JSONB 文本谓词（与检索主谓词同一 WHERE，避免先召回后过滤）。 */
    private static void appendMetadataFilter(StringBuilder sql, List<Object> params, KeywordFilter filter) {
        if (filter == null) return;
        if (filter.tenantId() != null) {
            sql.append(" AND metadata->>'tenantId' = ?");
            params.add(String.valueOf(filter.tenantId()));
        }
        for (Map.Entry<String, Object> entry : filter.equals().entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            if (!METADATA_KEY_PATTERN.matcher(entry.getKey().replace("-", "_")).matches()) continue;
            sql.append(" AND metadata->>'").append(entry.getKey().replace("'", "''")).append("' = ?");
            params.add(String.valueOf(entry.getValue()));
        }
    }

    // ===== chunk 列表（评测标注 / 离线扫描） =====

    public static String countChunks(String tableName, boolean byFile) {
        return "SELECT count(*) FROM " + tableName + filePredicate(byFile);
    }

    /** 按 chunkIndex 升序分页读取 chunk 原文与元数据。 */
    public static String selectChunkPage(String tableName, boolean byFile) {
        return "SELECT embedding_id, text, metadata FROM " + tableName + filePredicate(byFile)
                + " ORDER BY (metadata->>'chunkIndex')::int LIMIT ? OFFSET ?";
    }

    private static String filePredicate(boolean byFile) {
        return byFile ? " WHERE metadata->>'fileId' = ?" : "";
    }
}
