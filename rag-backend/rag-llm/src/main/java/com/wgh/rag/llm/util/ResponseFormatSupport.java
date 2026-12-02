package com.wgh.rag.llm.util;

import java.util.Locale;
import java.util.Set;

/**
 * 聊天窗口返回格式（TEXT / JSON_OBJECT / JSON_SCHEMA）与上游 provider 能力映射。
 *
 * <p>DashScope 只支持 {@code json_object}，不支持 {@code json_schema}；
 * 窗口默认 JSON_SCHEMA 时会降级为 JSON_OBJECT 并依赖本地 schema 校验，
 * 客户端显式请求 json_schema 而 provider 不支持时由入口返回 400。</p>
 */
public final class ResponseFormatSupport {

    public static final String TEXT = "TEXT";
    public static final String JSON_OBJECT = "JSON_OBJECT";
    public static final String JSON_SCHEMA = "JSON_SCHEMA";
    public static final String DEFAULT_TEXT = TEXT;

    /** 明确支持 response_format.json_schema 的 provider */
    private static final Set<String> JSON_SCHEMA_PROVIDERS =
            Set.of("OPENAI", "OPENAI_COMPATIBLE", "AZURE_OPENAI", "AZURE");

    private ResponseFormatSupport() {
    }

    /** 归一化返回格式：null/空/未知值一律回退 TEXT。 */
    public static String normalize(String value) {
        if (value == null || value.isBlank()) return DEFAULT_TEXT;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case TEXT, JSON_OBJECT, JSON_SCHEMA -> normalized;
            default -> DEFAULT_TEXT;
        };
    }

    /** 是否为合法枚举（用于窗口配置校验，未知值不允许静默落库）。 */
    public static boolean isValid(String value) {
        if (value == null || value.isBlank()) return false;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return TEXT.equals(normalized) || JSON_OBJECT.equals(normalized) || JSON_SCHEMA.equals(normalized);
    }

    public static boolean isJsonFormat(String format) {
        return JSON_OBJECT.equals(normalize(format)) || JSON_SCHEMA.equals(normalize(format));
    }

    public static boolean supportsJsonSchema(String provider) {
        return provider != null && JSON_SCHEMA_PROVIDERS.contains(provider.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * 按 provider 能力降级：仅当窗口配置为 JSON_SCHEMA 且 provider 不支持 schema 时降为 JSON_OBJECT。
     * 客户端显式请求的 json_schema 不走本方法，由入口直接返回 400。
     */
    public static String degradeIfUnsupported(String provider, String format) {
        String normalized = normalize(format);
        if (JSON_SCHEMA.equals(normalized) && !supportsJsonSchema(provider)) {
            return JSON_OBJECT;
        }
        return normalized;
    }
}
