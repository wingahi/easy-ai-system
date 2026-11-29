package com.wgh.rag.log.aspect;

import com.wgh.rag.common.constant.HttpConstants;
import com.wgh.rag.log.annotation.Audit;
import com.wgh.rag.log.constant.AuditConstants;
import com.wgh.rag.log.entity.AuditLog;
import com.wgh.rag.common.security.SecurityUtils;
import com.wgh.rag.common.security.TenantContext;
import com.wgh.rag.log.service.AuditLogService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.ApplicationContext;
import org.springframework.context.expression.BeanFactoryResolver;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * 审计切面：拦截 @Audit 标注的方法，异步写审计日志，失败不阻断主流程。
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class AuditAspect {

    private static final ExpressionParser SPEL_PARSER = new SpelExpressionParser();

    private final AuditLogService auditLogService;
    private final ApplicationContext applicationContext;

    @Around("@annotation(audit)")
    public Object around(ProceedingJoinPoint pjp, Audit audit) throws Throwable {
        // 在业务方法执行前解析目标租户：租户下线/停用后按 id 回查会失败，事后解析会退化成当前租户
        String auditTenantId = resolveAuditTenant(pjp, audit);
        String status = AuditConstants.STATUS_SUCCESS;
        String error = null;
        try {
            return pjp.proceed();
        } catch (Throwable t) {
            status = AuditConstants.STATUS_FAIL;
            error = t.getMessage();
            throw t;
        } finally {
            try {
                AuditLog entry = new AuditLog();
                entry.setUsername(SecurityUtils.currentUsername());
                // 默认记当前租户；平台管理员操作其它租户时由 tenantIdSpEL 解析目标租户
                entry.setTenantId(auditTenantId);
                entry.setAction(audit.action());
                entry.setResourceType(audit.resourceType());
                entry.setResourceId(extractResourceId(pjp.getArgs()));
                entry.setDetail(buildDetail(pjp, error));
                entry.setIp(currentIp());
                entry.setStatus(status);
                auditLogService.saveAsync(entry);
            } catch (Exception e) {
                log.warn("审计切面构造日志失败: {}", e.getMessage());
            }
        }
    }

    /**
     * 解析审计行的租户归属：配置了 {@code tenantIdSpEL} 时按入参（可引用 Spring Bean）求值，
     * 求值失败或结果为空时回退到当前 {@code TenantContext}。
     */
    private String resolveAuditTenant(ProceedingJoinPoint pjp, Audit audit) {
        String expression = audit.tenantIdSpEL();
        if (expression == null || expression.isBlank()) {
            return TenantContext.tenantIdOrDefault();
        }
        try {
            MethodSignature signature = (MethodSignature) pjp.getSignature();
            Method method = signature.getMethod();
            MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(
                    null, method, pjp.getArgs(), new DefaultParameterNameDiscoverer());
            context.setBeanResolver(new BeanFactoryResolver(applicationContext));
            Object value = SPEL_PARSER.parseExpression(expression).getValue(context);
            String tenantId = value == null ? null : String.valueOf(value).trim();
            return tenantId == null || tenantId.isEmpty() ? TenantContext.tenantIdOrDefault() : tenantId;
        } catch (Exception e) {
            log.warn("审计目标租户表达式解析失败: expr={}, err={}", expression, e.getMessage());
            return TenantContext.tenantIdOrDefault();
        }
    }

    /**
     * 尽力提取资源 ID：第一个 Long / String 类型参数（通常是 @PathVariable id）
     */
    private String extractResourceId(Object[] args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg instanceof Long || arg instanceof Integer) {
                return arg.toString();
            }
        }
        return null;
    }

    private String buildDetail(ProceedingJoinPoint pjp, String error) {
        MethodSignature signature = (MethodSignature) pjp.getSignature();
        String argsSummary = Arrays.stream(pjp.getArgs())
                .map(a -> a == null ? "null" : abbreviate(a.toString(), 100))
                .collect(Collectors.joining(", "));
        String detail = signature.getDeclaringType().getSimpleName() + "#" + signature.getName()
                + "(" + abbreviate(argsSummary, 300) + ")";
        if (error != null) {
            detail += " ERROR=" + abbreviate(error, 150);
        }
        return abbreviate(detail, 500);
    }

    private String currentIp() {
        try {
            ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs == null) return null;
            HttpServletRequest request = attrs.getRequest();
            String forwarded = request.getHeader(HttpConstants.HEADER_X_FORWARDED_FOR);
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
            return request.getRemoteAddr();
        } catch (Exception e) {
            return null;
        }
    }

    private String abbreviate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
