package com.wgh.rag.log.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 审计注解：标注在 controller 写操作方法上，由 AuditAspect 异步落审计日志
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audit {

    /**
     * 操作标识（如 KB_CREATE / MODEL_DELETE）
     */
    String action();

    /**
     * 资源类型（如 KNOWLEDGE_BASE / LLM_MODEL）
     */
    String resourceType() default "";

    /**
     * 可选：目标租户的 SpEL 表达式。平台管理员操作其它租户时，从入参解析目标租户记入审计行；
     * 留空则取当前 {@code TenantContext}。操作者身份始终按当前登录用户记录。
     *
     * <p>示例：{@code @tenantService.requireById(#id).code}、{@code #body['code']}。</p>
     */
    String tenantIdSpEL() default "";
}
