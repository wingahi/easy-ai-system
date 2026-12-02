package com.wgh.rag.chat.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.wgh.rag.data.entity.BaseEntity;
import com.wgh.rag.data.handler.BooleanToSmallintTypeHandler;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 聊天窗口实体
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wgh_chat_window")
public class ChatWindow extends BaseEntity {

    /**
     * 窗口名称
     */
    private String name;

    /**
     * 描述
     */
    private String description;

    /**
     * 使用的 LLM 模型 ID
     */
    private Long llmModelId;

    /**
     * 模型路由组（优先于 llmModelId：非空时走 ModelRouter 选链路；用于故障转移/多厂商负载）
     */
    @TableField(value = "model_route_group")
    private String modelRouteGroup;

    /**
     * 使用的知识库 ID（支持多个，JSON 数组）
     */
    private String knowledgeBaseIds;

    /**
     * System 提示词
     */
    private String systemPrompt;

    /**
     * 分享 Token（UUID，用于公开分享链接）
     */
    private String shareToken;

    /**
     * 是否启用分享
     */
    @TableField(typeHandler = BooleanToSmallintTypeHandler.class)
    private Boolean shareEnabled;

    /**
     * 状态：0-停用，1-启用
     */
    private Integer status;

    /**
     * 可见性：PRIVATE（仅自己）/ TEAM（团队内可读）/ PUBLIC（公开可读）
     */
    private String visibility;

    /**
     * 关联的工具配置 ID（JSON 数组）
     */
    private String toolIds;

    /**
     * 最大历史消息条数
     */
    private Integer maxHistoryMessages;

    /**
     * 温度参数
     */
    private Double temperature;

    /**
     * 返回格式：TEXT / JSON_OBJECT / JSON_SCHEMA（默认 TEXT）
     */
    private String responseFormat;

    /**
     * JSON_SCHEMA 模式下使用的 JSON Schema 原文
     */
    private String responseSchema;

    /**
     * JSON Schema 名称（OpenAI response_format.json_schema.name），默认 wgh.output
     */
    private String responseSchemaName;

    /**
     * RAG 评估方案：NONE / METRICS / LLM_JUDGE / BOTH
     */
    private String evaluationScheme;

    /**
     * LLM-as-judge 模型 ID 列表（JSON 数组），为空则自动选择 2 个不同 provider
     */
    private String judgeModelIds;

    /** 是否启用 Agent 自动规划执行（0 否 / 1 是） */
    @TableField(value = "agent_enabled")
    private Integer agentEnabled;
    /** Agent 计划最大步骤数（默认 15） */
    @TableField(value = "agent_max_steps")
    private Integer agentMaxSteps;
    /** Agent Planner 模型 ID（为空则继承 llmModelId） */
    @TableField(value = "agent_planner_model_id")
    private Long agentPlannerModelId;
    /** Agent Step Executor 模型 ID（为空则继承 llmModelId） */
    @TableField(value = "agent_executor_model_id")
    private Long agentExecutorModelId;
    /** Agent Critic 模型 ID 列表（JSON 数组，反思评估用） */
    @TableField(value = "agent_critic_model_ids")
    private String agentCriticModelIds;
    /** 反思评分阈值 0-10，低于此分触发重试 */
    @TableField(value = "agent_reflection_threshold")
    private Double agentReflectionThreshold;
    /** 是否允许计划中 HITL 节点（0 否 / 1 是） */
    @TableField(value = "agent_hitl_enabled")
    private Integer agentHitlEnabled;
    /** 绑定的工作流 ID（非空时每条用户消息触发一次完整工作流运行） */
    @TableField(value = "workflow_id")
    private Long workflowId;

    /** 是否启用 Rerank 重排序（0 否 / 1 是） */
    @TableField(value = "rerank_enabled", typeHandler = BooleanToSmallintTypeHandler.class)
    private Boolean rerankEnabled;

    /** Rerank 模型 ID（wgh_llm_model 中 model_type=RERANK 的记录） */
    @TableField(value = "rerank_model_id")
    private Long rerankModelId;

    /** 是否启用混合检索（向量 + 关键词 RRF 融合）（0 否 / 1 是） */
    @TableField(value = "hybrid_enabled", typeHandler = BooleanToSmallintTypeHandler.class)
    private Boolean hybridEnabled;

    /** 查询变换模式：NONE / REWRITE / MULTI_QUERY / HYDE */
    @TableField(value = "query_transform_mode")
    private String queryTransformMode;

    /** 查询变换执行模型 ID（CHAT 类型；为空则复用窗口聊天模型） */
    @TableField(value = "rewrite_model_id")
    private Long rewriteModelId;

    /** 是否启用语义缓存（相似问题直接返回缓存答案，跳过检索+LLM）（0 否 / 1 是） */
    @TableField(value = "semantic_cache_enabled", typeHandler = BooleanToSmallintTypeHandler.class)
    private Boolean semanticCacheEnabled;
}
