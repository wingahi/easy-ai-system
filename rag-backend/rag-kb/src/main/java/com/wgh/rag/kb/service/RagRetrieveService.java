package com.wgh.rag.kb.service;

import com.wgh.rag.common.exception.BusinessException;
import com.wgh.rag.common.metrics.RagMetrics;
import com.wgh.rag.common.result.ResultCode;
import com.wgh.rag.common.security.TenantContext;
import com.wgh.rag.config.property.RagProperties;
import com.wgh.rag.config.property.RetrievalFusionProperties;
import com.wgh.rag.kb.entity.KnowledgeBase;
import com.wgh.rag.kb.mapper.KnowledgeBaseMapper;
import com.wgh.rag.kb.port.KeywordFilter;
import com.wgh.rag.kb.port.KeywordHit;
import com.wgh.rag.kb.port.KeywordSearchPort;
import com.wgh.rag.kb.port.VectorStorePort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wgh.rag.kb.port.vector.VectorFilter;
import com.wgh.rag.kb.port.vector.VectorMatch;
import com.wgh.rag.llm.entity.EmbeddingModelConfig;
import com.wgh.rag.llm.factory.ModelCacheManager;
import com.wgh.rag.llm.mapper.EmbeddingModelMapper;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * RAG 检索服务 - 封装 VectorStoreService.search()（pgvector 向量检索）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RagRetrieveService {

    /** Rerank 开启时的候选放大倍数与上限 */
    private static final int RERANK_CANDIDATE_FACTOR = 3;
    private static final int RERANK_CANDIDATE_MAX = 30;
    /** 截断预算安全系数：只用到模型上限的 90%，覆盖分词误差 */
    private static final double EMBEDDING_INPUT_SAFETY_RATIO = 0.9;
    /** 模型配置缺失时的保守兜底上限 */
    private static final int DEFAULT_EMBEDDING_MAX_INPUT_TOKENS = 2048;
    /** 判定 query 压缩用的 JSON 解析器（只读，线程安全） */
    private static final ObjectMapper QUERY_COMPRESS_MAPPER = new ObjectMapper();

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final ModelCacheManager modelCacheManager;
    private final VectorStorePort vectorStoreService;
    private final RagProperties ragProperties;
    private final RerankService rerankService;
    private final KeywordSearchPort keywordSearchService;
    private final QueryTransformService queryTransformService;
    private final RagMetrics metrics;

    /** RRF 权重配置；字段注入避免改变既有构造器签名，未注入时使用默认权重。 */
    @Autowired(required = false)
    private RetrievalFusionProperties fusionProperties;

    /** 嵌入模型配置读取；字段注入避免改变既有构造器签名，未注入时按默认上限截断。 */
    @Autowired(required = false)
    private EmbeddingModelMapper embeddingModelMapper;

    /**
     * 多知识库联合检索（默认配置，不做增强）
     */
    @Transactional(readOnly = true)
    public List<EmbeddingMatch<TextSegment>> searchMultiple(List<Long> kbIds, String queryText) {
        return searchMultiple(kbIds, queryText, RetrievalOptions.defaults()).matches();
    }

    /**
     * 多知识库联合检索（带耗时/命中指标埋点）。
     */
    @Transactional(readOnly = true)
    public RetrieveResult searchMultiple(List<Long> kbIds, String queryText, RetrievalOptions options) {
        RetrievalOptions opts = options != null ? options : RetrievalOptions.defaults();
        long start = System.nanoTime();
        try {
            // 一次查询同时完成存在性校验与后续检索所需字段，避免同一 kbId 查两次库
            List<KnowledgeBase> kbs = loadKbs(kbIds);
            RetrieveResult result = doSearchMultiple(kbs, queryText, opts);
            metrics.recordRetrieval(System.nanoTime() - start,
                    opts.hybridEnabled(), opts.rerankEnabled(), !result.matches().isEmpty());
            return result;
        } catch (RuntimeException e) {
            metrics.recordRetrieval(System.nanoTime() - start, opts.hybridEnabled(), opts.rerankEnabled(), false);
            metrics.recordRetrievalError();
            throw e;
        }
    }

    /**
     * 检索入口统一校验知识库存在性，并一次性取出检索所需字段；
     * 抛出 RESOURCE_NOT_FOUND 的语义与原先逐库校验保持一致。
     */
    private List<KnowledgeBase> loadKbs(List<Long> kbIds) {
        if (kbIds == null || kbIds.isEmpty()) return List.of();
        List<KnowledgeBase> kbs = new ArrayList<>(kbIds.size());
        for (Long kbId : kbIds) {
            KnowledgeBase kb = kbId != null ? knowledgeBaseMapper.selectById(kbId) : null;
            if (kb == null) {
                throw new BusinessException(ResultCode.RESOURCE_NOT_FOUND, "知识库不存在");
            }
            kbs.add(kb);
        }
        return kbs;
    }

    /**
     * 多知识库联合检索 - 按 embeddingModelId 分组（不同模型维度不同，不能共享 query 向量）。
     * 开启 Rerank 时：向量候选放大至 min(topK*3, 30)，重排序后取 topK；失败降级为原始向量序。
     */
    private RetrieveResult doSearchMultiple(List<KnowledgeBase> kbs, String queryText, RetrievalOptions opts) {
        if (kbs == null || kbs.isEmpty()) return RetrieveResult.empty();
        String kbMode = kbs.size() > 1 ? "multi" : "single";
        metrics.recordFanoutKbCount(kbs.size());

        RagProperties.Retrieve retrieve = ragProperties.getRetrieve();
        // 评测可显式指定 K；否则用全局配置
        int topK = opts.topK() != null && opts.topK() > 0
                ? opts.topK()
                : (retrieve.getTopK() != null ? retrieve.getTopK() : 5);
        // minScore 默认 0.55：cosine 相似度下 0.3 噪声过多
        double minScore = retrieve.getMinScore() != null ? retrieve.getMinScore() : 0.55;
        // 查询变换（REWRITE / MULTI_QUERY / HYDE），任何失败降级为原查询
        QueryTransformService.TransformResult transform = opts.transformEnabled()
                ? queryTransformService.transform(queryText, opts.queryTransformMode(), opts.transformModelId())
                : new QueryTransformService.TransformResult(List.of(queryText), List.of(), false, 0);
        List<String> vectorQueries = transform.vectorQueries();

        // 混合检索 / Rerank / 多查询变换都需要更大的候选池
        boolean needCandidates = opts.rerankEnabled() || opts.hybridEnabled() || vectorQueries.size() > 1;
        int candidateTopN = needCandidates ? Math.min(topK * RERANK_CANDIDATE_FACTOR, RERANK_CANDIDATE_MAX) : topK;
        int keywordTopN = retrieve.getKeywordTopN() != null ? retrieve.getKeywordTopN() : 10;

        // 按 embeddingModelId 分组
        java.util.Map<Long, List<KnowledgeBase>> byModel = new java.util.LinkedHashMap<>();
        for (KnowledgeBase kb : kbs) {
            if (kb.getCollectionName() == null || kb.getEmbeddingModelId() == null) continue;
            byModel.computeIfAbsent(kb.getEmbeddingModelId(), k -> new ArrayList<>()).add(kb);
        }
        if (byModel.isEmpty()) {
            log.warn("searchMultiple: 未找到可用的 EmbeddingModel, kbIds={}",
                    kbs.stream().map(KnowledgeBase::getId).toList());
            return RetrieveResult.empty();
        }

        // 非默认租户在召回层做租户断言：端口侧过滤 metadata.tenantId，避免未来换向量引擎后丢失隔离。
        // 默认租户（含无上下文的后台/维护链路）不加条件，保持存量向量（无 tenantId）可读，行为与改造前一致。
        String scopedTenant = scopedTenant();
        VectorFilter vectorFilter = scopedTenant == null ? VectorFilter.none() : VectorFilter.byTenant(scopedTenant);
        KeywordFilter keywordFilter = scopedTenant == null ? KeywordFilter.none() : KeywordFilter.byTenant(scopedTenant);

        // 每个变换查询一条向量召回路；关键词路始终用原查询（一条）
        List<List<EmbeddingMatch<TextSegment>>> rankedLists = new ArrayList<>();
        List<EmbeddingMatch<TextSegment>> keywordMatches = new ArrayList<>();
        for (var entry : byModel.entrySet()) {
            EmbeddingModel embeddingModel = modelCacheManager.getEmbeddingModel(entry.getKey());
            if (embeddingModel == null) {
                log.warn("EmbeddingModel id={} 不可用，跳过 {} 个知识库", entry.getKey(), entry.getValue().size());
                continue;
            }
            // 同组共享 embedding 模型，逐查询 embed 一次；超长 query 先按模型输入上限截断
            Long embeddingModelId = entry.getKey();
            List<Embedding> queryEmbeddings = new ArrayList<>(vectorQueries.size());
            for (String vq : vectorQueries) {
                queryEmbeddings.add(embeddingModel.embed(prepareQueryForEmbedding(vq, embeddingModelId)).content());
            }
            List<List<EmbeddingMatch<TextSegment>>> variantLists = new ArrayList<>();
            for (int i = 0; i < vectorQueries.size(); i++) variantLists.add(new ArrayList<>());
            for (KnowledgeBase kb : entry.getValue()) {
                try {
                    for (int qi = 0; qi < queryEmbeddings.size(); qi++) {
                        long vectorStart = System.nanoTime();
                        List<VectorMatch> matches = vectorStoreService.search(kb.getCollectionName(),
                                queryEmbeddings.get(qi).vector(), candidateTopN, minScore, vectorFilter);
                        metrics.recordBackendLatency(vectorStoreService.backendName(), kbMode,
                                System.nanoTime() - vectorStart);
                        for (VectorMatch match : matches) {
                            variantLists.get(qi).add(toEmbeddingMatch(match));
                        }
                    }
                    if (opts.hybridEnabled()) {
                        long keywordStart = System.nanoTime();
                        List<KeywordHit> hits = keywordSearchService.search(kb.getCollectionName(), queryText,
                                keywordTopN, keywordFilter, kb.getId());
                        metrics.recordBackendLatency(keywordSearchService.backendName(), kbMode,
                                System.nanoTime() - keywordStart);
                        for (KeywordHit hit : hits) {
                            keywordMatches.add(toEmbeddingMatch(hit));
                        }
                    }
                } catch (Exception e) {
                    log.error("搜索知识库 {} 失败", kb.getId(), e);
                }
            }
            rankedLists.addAll(variantLists);
        }

        // 多路融合：多路（多查询变体和/或关键词路）→ RRF；单路 → 原始分数序
        List<List<EmbeddingMatch<TextSegment>>> allLists = new ArrayList<>(rankedLists);
        boolean keywordParticipates = opts.hybridEnabled() && !keywordMatches.isEmpty();
        if (keywordParticipates) allLists.add(keywordMatches);

        List<EmbeddingMatch<TextSegment>> fused;
        Set<String> keywordOnlyIds = Set.of();
        if (allLists.size() > 1) {
            fused = RrfFusion.fuse(allLists, rrfWeights(rankedLists.size(), keywordParticipates),
                    rrfK(), candidateTopN);
            if (keywordParticipates) {
                Set<String> vectorIds = rankedLists.stream().flatMap(List::stream)
                        .map(EmbeddingMatch::embeddingId).filter(Objects::nonNull).collect(Collectors.toSet());
                keywordOnlyIds = keywordMatches.stream()
                        .map(EmbeddingMatch::embeddingId)
                        .filter(id -> id != null && !vectorIds.contains(id))
                        .collect(Collectors.toSet());
            }
        } else {
            List<EmbeddingMatch<TextSegment>> single = allLists.isEmpty()
                    ? new ArrayList<>() : new ArrayList<>(allLists.get(0));
            single.sort((a, b) -> {
                Double sa = a.score();
                Double sb = b.score();
                return Double.compare(sb != null ? sb : 0.0, sa != null ? sa : 0.0);
            });
            fused = single.stream().limit(candidateTopN).toList();
        }

        // 分数语义：单路原始分数为余弦相似度；多路融合为 RRF 分数（仅 Rerank 后才是相关性分数）
        RetrieveResult.ScoreType scoreType = allLists.size() > 1
                ? RetrieveResult.ScoreType.RRF : RetrieveResult.ScoreType.COSINE;

        // Rerank 始终面向原查询（保留用户意图）
        if (!opts.rerankEnabled()) {
            List<EmbeddingMatch<TextSegment>> top = fused.stream().limit(topK).toList();
            return new RetrieveResult(enrichKbNames(top, kbs), false, 0,
                    opts.hybridEnabled(), keywordOnlyIds,
                    transform.transformedQueries(), transform.latencyMs(), scoreType);
        }
        RetrieveResult reranked = applyRerank(fused, queryText, opts.rerankModelId(), topK);
        return new RetrieveResult(enrichKbNames(reranked.matches(), kbs),
                reranked.rerankApplied(), reranked.rerankLatencyMs(),
                opts.hybridEnabled(), keywordOnlyIds,
                transform.transformedQueries(), transform.latencyMs(),
                reranked.rerankApplied() ? RetrieveResult.ScoreType.RERANK : scoreType);
    }

    /**
     * 需要做租户断言时的租户编码；默认租户与无上下文场景返回 {@code null}（不加过滤）。
     */
    private String scopedTenant() {
        String tenantId = TenantContext.currentTenantId();
        if (tenantId == null || tenantId.isBlank() || TenantContext.DEFAULT_TENANT.equals(tenantId)) {
            return null;
        }
        return tenantId;
    }

    /** RRF 常数 k：默认 60，配置非法值回落到默认。 */
    private int rrfK() {
        Integer configured = fusionProperties != null ? fusionProperties.getRrfK() : null;
        return configured != null && configured > 0 ? configured : RrfFusion.DEFAULT_K;
    }

    /**
     * 构造与 allLists 对齐的权重：向量路按 vector-weight，关键词路（若参与）按 keyword-weight。
     * 默认均为 1.0，与引入权重前结果一致。
     */
    private List<Double> rrfWeights(int vectorListCount, boolean keywordParticipates) {
        double vectorWeight = positiveOrDefault(
                fusionProperties != null ? fusionProperties.getVectorWeight() : null, 1.0);
        double keywordWeight = positiveOrDefault(
                fusionProperties != null ? fusionProperties.getKeywordWeight() : null, 1.0);
        List<Double> weights = new ArrayList<>(vectorListCount + (keywordParticipates ? 1 : 0));
        for (int i = 0; i < vectorListCount; i++) {
            weights.add(vectorWeight);
        }
        if (keywordParticipates) {
            weights.add(keywordWeight);
        }
        return weights;
    }

    private static double positiveOrDefault(Double value, double fallback) {
        return value == null || value <= 0 ? fallback : value;
    }

    /**
     * 补齐存量向量的知识库名称。
     * <p>
     * 历史向量没有 {@code kbName} 元数据（写入侧后补），读取侧不能因此显示 null：
     * 优先按 chunk 的 {@code kbId} 回查本次检索已加载的知识库；单库检索且缺失 kbId 时直接用该库名称。
     * 新写入的数据已带 kbName，这里原样返回，不重复构造。
     */
    private List<EmbeddingMatch<TextSegment>> enrichKbNames(List<EmbeddingMatch<TextSegment>> matches,
                                                            List<KnowledgeBase> kbs) {
        if (matches == null || matches.isEmpty() || kbs == null || kbs.isEmpty()) return matches;
        java.util.Map<Long, String> nameByKbId = new java.util.HashMap<>();
        for (KnowledgeBase kb : kbs) {
            if (kb.getId() != null && kb.getName() != null) nameByKbId.put(kb.getId(), kb.getName());
        }
        String singleKbName = kbs.size() == 1 ? kbs.get(0).getName() : null;
        List<EmbeddingMatch<TextSegment>> enriched = new ArrayList<>(matches.size());
        for (EmbeddingMatch<TextSegment> match : matches) {
            enriched.add(enrichKbName(match, nameByKbId, singleKbName));
        }
        return enriched;
    }

    private EmbeddingMatch<TextSegment> enrichKbName(EmbeddingMatch<TextSegment> match,
                                                      java.util.Map<Long, String> nameByKbId,
                                                      String singleKbName) {
        TextSegment segment = match.embedded();
        if (segment == null || segment.metadata() == null) return match;

        String existingName;
        try {
            existingName = segment.metadata().getString("kbName");
        } catch (RuntimeException e) {
            existingName = null;
        }
        if (existingName != null && !existingName.isBlank()) return match;

        Long kbId;
        try {
            kbId = segment.metadata().getLong("kbId");
        } catch (RuntimeException e) {
            kbId = null;
        }
        String resolved = kbId != null ? nameByKbId.get(kbId) : singleKbName;
        if (resolved == null) return match;

        java.util.Map<String, Object> meta = new java.util.HashMap<>(segment.metadata().toMap());
        meta.put("kbName", resolved);
        return new EmbeddingMatch<>(match.score(), match.embeddingId(), match.embedding(),
                TextSegment.from(segment.text(), Metadata.from(meta)));
    }

    /**
     * 检索 query 送入 embedding 前先做本地确定性压缩，保留 ruleId/规则名/关键词/窗口证据等检索信号；
     * 压缩后仍超模型上限时，回退到逐 code point 的安全截断兜底。
     */
    private String prepareQueryForEmbedding(String query, Long embeddingModelId) {
        if (query == null || query.isEmpty()) return query;
        String modelName = resolveEmbeddingModelName(embeddingModelId);
        int limitTokens = resolveEmbeddingMaxInputTokens(modelName);
        long budgetUnits = Math.max(1, (long) Math.floor(limitTokens * EMBEDDING_INPUT_SAFETY_RATIO));
        if (estimateTokenUnits(query) <= budgetUnits) return query;

        long startedAt = System.nanoTime();
        String compressed = compressQuery(query, (int) budgetUnits);
        int compressedChars = compressed == null ? 0 : compressed.length();
        String prepared = compressed == null || compressed.isEmpty() ? query : compressed;
        boolean fallbackTruncated = false;
        if (estimateTokenUnits(prepared) > budgetUnits) {
            prepared = truncateToBudget(prepared, budgetUnits);
            fallbackTruncated = true;
        }
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;
        log.warn("embedding query 已压缩: modelId={}, model={}, limitTokens={}, originalChars={}, "
                        + "compressedChars={}, finalChars={}, elapsedMs={}, fallbackTruncated={}",
                embeddingModelId, modelName, limitTokens, query.length(), compressedChars,
                prepared.length(), elapsedMs, fallbackTruncated);
        return prepared;
    }

    /**
     * 本地确定性压缩：判定 query 是 JSON 时，仅保留 ruleId、规则名、分类/严重度、
     * 关键词、正反例要点、窗口转写/OCR/视觉信号等检索信号，丢弃阈值等冗余字段。
     * 非 JSON 或解析失败返回 null，交由截断兜底。
     */
    private String compressQuery(String query, int budgetChars) {
        try {
            JsonNode root = QUERY_COMPRESS_MAPPER.readTree(query);
            if (root == null || !root.isObject()) return null;
            JsonNode window = root.path("window");
            // 兼容两种结构：rulePack 在顶层，或嵌套在 window 内
            JsonNode rulePack = window.has("rulePack") ? window.path("rulePack") : root.path("rulePack");
            JsonNode rules = rulePack.path("rules");
            if (!rules.isArray() || rules.size() == 0) return null;

            // 先保留较多细节；若仍超预算，退化为只保留 ruleId/规则名/关键词/实体等强检索信号
            String rich = assembleCompressedQuery(root, window, rules, rulePack, true);
            if (rich.codePointCount(0, rich.length()) <= budgetChars) return rich;
            return assembleCompressedQuery(root, window, rules, rulePack, false);
        } catch (Exception e) {
            log.debug("query 压缩失败，回退截断兜底: {}", e.getMessage());
            return null;
        }
    }

    private String assembleCompressedQuery(JsonNode root, JsonNode window, JsonNode rules,
                                           JsonNode rulePack, boolean rich) {
        StringBuilder sb = new StringBuilder(rich ? 3072 : 1536);
        sb.append("task=").append(root.path("taskId").asText(""))
                .append(" pack=").append(root.path("rulePackId").asText(rulePack.path("rulePackId").asText("")))
                .append(' ').append(root.path("rulePackVersion").asText(rulePack.path("version").asText("")))
                .append(" instruction=").append(clip(root.path("instruction").asText(""), rich ? 120 : 60))
                .append('\n');
        for (JsonNode rule : rules) {
            sb.append("rule ").append(rule.path("ruleId").asText(""))
                    .append(" | ").append(rule.path("title").asText(""))
                    .append(" | ").append(rule.path("category").asText(""))
                    .append('/').append(rule.path("subCategory").asText(""))
                    .append(" | ").append(rule.path("severity").asText(""))
                    .append(" | kw=").append(textArray(rule.path("match").path("anyKeywords"), rich ? 12 : 8, 24))
                    .append(" | ocrKw=").append(textArray(rule.path("match").path("ocrKeywords"), rich ? 8 : 6, 24));
            if (rich) {
                sb.append(" | guidance=").append(clip(rule.path("promptGuidance").asText(""), 120))
                        .append(" | pos=").append(textArray(rule.path("positiveExamples"), 2, 80))
                        .append(" | neg=").append(textArray(rule.path("negativeExamples"), 1, 80));
            }
            sb.append('\n');
        }
        sb.append("window seg=").append(window.path("segmentId").asText(""))
                .append(" ms=").append(window.path("startMs").asLong()).append('-')
                .append(window.path("endMs").asLong())
                .append(" transcript=").append(clip(window.path("transcript").asText(""), rich ? 200 : 120))
                .append(" ocr=").append(clip(window.path("ocrText").asText(""), rich ? 120 : 80))
                .append(" flags=").append(textArray(window.path("visualFlags"), 10, 24));
        JsonNode persons = window.path("signals").path("persons");
        if (persons.isArray() && persons.size() > 0) {
            sb.append(" persons=");
            int count = Math.min(persons.size(), rich ? 3 : 2);
            for (int i = 0; i < count; i++) {
                JsonNode person = persons.get(i);
                if (i > 0) sb.append(';');
                sb.append(person.path("personKey").asText(""))
                        .append(":face=").append(person.path("faceVisible").asBoolean(false))
                        .append(",gaze=").append(person.path("gaze").path("onCamera").asBoolean(false))
                        .append(",gesture=").append(person.path("gesture").path("label").asText(""));
            }
        }
        return sb.toString();
    }

    private static String clip(String text, int maxChars) {
        if (text == null) return "";
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "…";
    }

    private static String textArray(JsonNode array, int maxItems, int maxCharsPerItem) {
        if (array == null || !array.isArray() || array.size() == 0) return "[]";
        StringBuilder sb = new StringBuilder("[");
        int count = Math.min(array.size(), maxItems);
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append(',');
            sb.append(clip(array.get(i).asText(""), maxCharsPerItem));
        }
        return sb.append(']').toString();
    }

    /** 逐 code point 截断到预算内，不会切断多字节字符或代理对。 */
    private String truncateToBudget(String query, long budgetUnits) {
        StringBuilder kept = new StringBuilder(Math.min(query.length(), (int) Math.min(budgetUnits * 2, Integer.MAX_VALUE)));
        long usedUnits = 0;
        int index = 0;
        while (index < query.length()) {
            int codePoint = query.codePointAt(index);
            int cost = tokenUnitsOf(codePoint);
            if (usedUnits + cost > budgetUnits) break;
            kept.appendCodePoint(codePoint);
            usedUnits += cost;
            index += Character.charCount(codePoint);
        }
        return kept.toString();
    }

    private String resolveEmbeddingModelName(Long embeddingModelId) {
        if (embeddingModelMapper == null) return null;
        try {
            EmbeddingModelConfig config = embeddingModelMapper.selectById(embeddingModelId);
            return config != null ? config.getModelName() : null;
        } catch (RuntimeException e) {
            log.warn("读取 embedding 模型配置失败, modelId={}: {}", embeddingModelId, e.getMessage());
            return null;
        }
    }

    private int resolveEmbeddingMaxInputTokens(String modelName) {
        RagProperties.Embedding embedding = ragProperties.getEmbedding();
        if (embedding != null) {
            if (modelName != null && embedding.getMaxInputTokens() != null) {
                Integer configured = embedding.getMaxInputTokens().get(modelName);
                if (configured != null && configured > 0) return configured;
            }
            Integer fallback = embedding.getDefaultMaxInputTokens();
            if (fallback != null && fallback > 0) return fallback;
        }
        return DEFAULT_EMBEDDING_MAX_INPUT_TOKENS;
    }

    /** 保守估算：每个 code point 记 1 token，确保不会低估上游分词后长度。 */
    private static int tokenUnitsOf(int codePoint) {
        return 1;
    }

    private static long estimateTokenUnits(String text) {
        return text.codePointCount(0, text.length());
    }

    /**
     * Rerank 重排序：候选 → RERANK 模型 → 按新分数取 topK；任何异常降级为原始向量序
     */
    private RetrieveResult applyRerank(List<EmbeddingMatch<TextSegment>> candidates, String queryText,
                                       Long rerankModelId, int topK) {
        if (candidates.size() <= 1) {
            return new RetrieveResult(candidates.stream().limit(topK).toList(), false, 0);
        }
        long start = System.currentTimeMillis();
        try {
            List<TextSegment> segments = candidates.stream().map(EmbeddingMatch::embedded).toList();
            List<Double> scores = rerankService.scoreAll(segments, queryText, rerankModelId);
            List<EmbeddingMatch<TextSegment>> reranked = new ArrayList<>(candidates.size());
            for (int i = 0; i < candidates.size(); i++) {
                EmbeddingMatch<TextSegment> m = candidates.get(i);
                double score = i < scores.size() ? scores.get(i) : 0.0;
                reranked.add(new EmbeddingMatch<>(score, m.embeddingId(), m.embedding(), m.embedded()));
            }
            reranked.sort((a, b) -> Double.compare(
                    b.score() != null ? b.score() : 0.0,
                    a.score() != null ? a.score() : 0.0));
            long latency = System.currentTimeMillis() - start;
            log.info("Rerank 完成: modelId={}, 候选={}, 耗时={}ms", rerankModelId, candidates.size(), latency);
            return new RetrieveResult(reranked.stream().limit(topK).toList(), true, latency);
        } catch (Exception e) {
            log.warn("Rerank 失败，降级为原始向量序: {}", e.getMessage());
            return new RetrieveResult(candidates.stream().limit(topK).toList(), false,
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * 端口命中 → 编排层统一表示（保留 embeddingId 供 RRF 去重/融合）。
     */
    private EmbeddingMatch<TextSegment> toEmbeddingMatch(VectorMatch match) {
        String text = match.text() != null ? match.text() : "";
        return new EmbeddingMatch<>(match.score(), match.id(), null,
                TextSegment.from(text, Metadata.from(match.metadata())));
    }

    private EmbeddingMatch<TextSegment> toEmbeddingMatch(KeywordHit hit) {
        String text = hit.text() != null ? hit.text() : "";
        return new EmbeddingMatch<>(hit.score(), hit.id(), null,
                TextSegment.from(text, Metadata.from(hit.metadata())));
    }

    /**
     * 判断 match 是否有效（score > minScore）
     */
    public boolean isHit(EmbeddingMatch<TextSegment> match, double minScore) {
        return match.score() != null && match.score() >= minScore;
    }

    /**
     * 安全获取 metadata 字符串
     */
    public String getMetadataString(TextSegment segment, String key) {
        if (segment == null || segment.metadata() == null) return null;
        return segment.metadata().getString(key);
    }
}
