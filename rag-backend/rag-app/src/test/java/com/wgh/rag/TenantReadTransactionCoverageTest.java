package com.wgh.rag;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 兜底守卫：扫描 main 源码，禁止「公有方法里裸读租户表」。
 *
 * <p>背景：租户表启用了 RLS，GUC {@code app.tenant_id} 只在事务开启时下发。
 * 公有方法若直接 {@code xxxMapper.selectXxx(...)} 且自身没有事务、也没有使用
 * {@code TenantTransactionTemplate} / {@code PlatformScanTemplate} / 预认证角色模板，
 * 运行时会静默返回 0 行（或更新 0 行），此类缺陷很难在 H2 单测里暴露。</p>
 *
 * <p>判定规则：方法体内出现白名单表的 {@code xxxMapper.select*} / {@code jdbcTemplate.query*}，
 * 且方法签名上无 {@code @Transactional}、方法体也没有任何租户事务标记 → 判为违规。
 * 私有方法不在检查范围（由调用方的上下文负责），确有调用方保护的方法登记在 {@link #ALLOWLIST}。</p>
 */
@DisplayName("租户表读取事务覆盖守卫")
class TenantReadTransactionCoverageTest {

    /** 方法体中出现任一标记，即认为读取由租户事务/平台扫描/预认证角色保护。 */
    private static final List<String> PROTECTION_MARKERS = List.of(
            "TenantTransactionTemplate",
            "new TransactionTemplate(",
            "transactions.execute",
            "executeNew",
            "readInTenant",
            "inTenantRead",
            "inTenantWrite",
            "inTenantTransaction",
            "readInLinkTenant",
            "readTx(",
            "writeTx(",
            "readOnlyTx(",
            "platformScan",
            "runReadOnlyAs",
            "runReadWriteAs",
            "TenantContext.callWith");

    /**
     * 由调用方事务保护、本方法不再重复开事务的入口（键：类名#方法名，值：保护来源）。
     * 新增条目必须写明调用方事务位置，避免成为绕过守卫的暗门。
     */
    private static final Map<String, String> ALLOWLIST = Map.of(
            "ChatShareTargetAdapter#findSession", "仅由 ShareLinkService.create(@Transactional) 调用",
            "KnowledgeBaseShareTargetAdapter#exists", "仅由 ShareLinkService.create(@Transactional) 调用");

    @Test
    @DisplayName("公有读入口必须处于租户事务内")
    void noPublicTenantReadWithoutTransaction() throws IOException {
        Path backend = backendRoot();
        Set<String> tenantTables = tenantTables(backend);
        Map<String, String> mapperTables = mapperTables(backend);

        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(backend)) {
            for (Path file : files.filter(p -> p.toString().contains("/src/main/java/"))
                    .filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (!text.contains("Mapper.select") && !text.contains("jdbcTemplate.query")) {
                    continue;
                }
                Map<String, String> fieldTypes = fieldTypes(text);
                for (MethodBlock method : methodBlocks(text)) {
                    if (method.annotations.contains("@Transactional")) {
                        continue;
                    }
                    if (PROTECTION_MARKERS.stream()
                            .anyMatch(marker -> method.body.toLowerCase().contains(marker.toLowerCase()))) {
                        continue;
                    }
                    Set<String> tables = tenantTablesRead(method.body, fieldTypes, mapperTables, tenantTables);
                    if (tables.isEmpty()) {
                        continue;
                    }
                    String key = method.declaringClass + "#" + method.name;
                    if (ALLOWLIST.containsKey(key)) {
                        continue;
                    }
                    violations.add(String.format("%s#%s (L%d) 裸读租户表 %s —— 加 @Transactional(readOnly=true)，"
                                    + "或在方法内用 TenantTransactionTemplate 包住读取",
                            method.declaringClass, method.name, method.line, tables));
                }
            }
        }

        assertThat(violations)
                .as("以下公有方法在无事务上下文读取租户表，RLS 会把结果过滤成 0 行：" + System.lineSeparator())
                .isEmpty();
    }

    // ---------- 源码解析 ----------

    private Path backendRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (Path p = dir; p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("rag-data")) && Files.isDirectory(p.resolve("rag-kb"))) {
                return p;
            }
        }
        throw new IllegalStateException("未找到 rag-backend 根目录，user.dir=" + dir);
    }

    private Set<String> tenantTables(Path backend) throws IOException {
        Path registry = backend.resolve("rag-data/src/main/java/com/wgh/rag/data/tenant/TenantTableRegistry.java");
        return new LinkedHashSet<>(strings(Files.readString(registry, StandardCharsets.UTF_8), "\"(wgh_[a-z0-9_]+)\""));
    }

    /** mapper 接口 -> 表名（实体 @TableName 优先，缺省按类名转下划线）。 */
    private Map<String, String> mapperTables(Path backend) throws IOException {
        Map<String, String> entityTable = new HashMap<>();
        Map<String, String> mapperEntity = new HashMap<>();
        try (Stream<Path> files = Files.walk(backend)) {
            for (Path file : files.filter(p -> p.toString().contains("/src/main/java/"))
                    .filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                String simpleName = file.getFileName().toString().replace(".java", "");
                if (file.toString().contains("/entity/")) {
                    String table = firstGroup(text, "@TableName\\(\\s*(?:value\\s*=\\s*)?\"(wgh_[a-z0-9_]+)\"");
                    entityTable.put(simpleName, table != null ? table : "wgh_" + toSnake(simpleName));
                }
                if (file.toString().contains("/mapper/")) {
                    String entity = firstGroup(text, "extends\\s+BaseMapper<\\s*(\\w+)\\s*>");
                    if (entity != null) {
                        mapperEntity.put(simpleName, entity);
                    }
                }
            }
        }
        Map<String, String> result = new HashMap<>();
        mapperEntity.forEach((mapper, entity) -> result.put(mapper, entityTable.get(entity)));
        return result;
    }

    /** 字段名 -> 字段类型（仅 *Mapper 字段）。 */
    private Map<String, String> fieldTypes(String text) {
        Map<String, String> result = new HashMap<>();
        Matcher m = Pattern.compile("(\\w+Mapper)\\s+(\\w+)\\s*;").matcher(text);
        while (m.find()) {
            result.put(m.group(2), m.group(1));
        }
        return result;
    }

    private Set<String> tenantTablesRead(String body, Map<String, String> fieldTypes,
                                         Map<String, String> mapperTables, Set<String> tenantTables) {
        Set<String> tables = new LinkedHashSet<>();
        Matcher m = Pattern.compile("(?:this\\.)?(\\w+)\\.(select\\w*|query\\w*)").matcher(body);
        while (m.find()) {
            String type = fieldTypes.get(m.group(1));
            String table = type == null ? null : mapperTables.get(type);
            if (table != null && tenantTables.contains(table)) {
                tables.add(table);
            }
        }
        return tables;
    }

    private List<MethodBlock> methodBlocks(String text) {
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        List<String> sanitized = new ArrayList<>(lines.size());
        boolean inBlockComment = false;
        for (String raw : lines) {
            String line = raw;
            if (inBlockComment) {
                int end = line.indexOf("*/");
                if (end < 0) {
                    sanitized.add("");
                    continue;
                }
                line = line.substring(end + 2);
                inBlockComment = false;
            }
            int blockStart = line.indexOf("/*");
            if (blockStart >= 0) {
                int blockEnd = line.indexOf("*/", blockStart + 2);
                if (blockEnd >= 0) {
                    line = line.substring(0, blockStart) + line.substring(blockEnd + 2);
                } else {
                    line = line.substring(0, blockStart);
                    inBlockComment = true;
                }
            }
            int lineComment = line.indexOf("//");
            if (lineComment >= 0) {
                line = line.substring(0, lineComment);
            }
            sanitized.add(line.replaceAll("\"(\\\\.|[^\"\\\\])*\"", "\"\""));
        }

        String declaringClass = firstGroup(text, "class\\s+(\\w+)");
        List<MethodBlock> methods = new ArrayList<>();
        int depth = 0;
        int i = 0;
        while (i < sanitized.size()) {
            String line = sanitized.get(i);
            boolean topLevel = depth == 1;
            Matcher sig = Pattern.compile("^\\s{4}(public|protected)\\s+.*?\\b(\\w+)\\s*\\(").matcher(line);
            if (topLevel && sig.find() && !line.trim().startsWith("return")) {
                String name = sig.group(2);
                List<String> annotations = new ArrayList<>();
                int j = i - 1;
                while (j >= 0) {
                    String prev = sanitized.get(j).trim();
                    if (prev.startsWith("@")) {
                        annotations.add(prev);
                    } else if (!prev.isEmpty()) {
                        break;
                    }
                    j--;
                }
                StringBuilder body = new StringBuilder();
                int bodyDepth = 0;
                int k = i;
                boolean started = false;
                while (k < sanitized.size()) {
                    String current = sanitized.get(k);
                    bodyDepth += count(current, '{') - count(current, '}');
                    body.append(current).append('\n');
                    if (!started && current.contains("{")) {
                        started = true;
                    }
                    if (started && bodyDepth <= 0) {
                        break;
                    }
                    k++;
                }
                methods.add(new MethodBlock(declaringClass, name, i + 1, String.join(" ", annotations), body.toString()));
                depth = 1;
                i = k + 1;
                continue;
            }
            depth += count(line, '{') - count(line, '}');
            i++;
        }
        return methods;
    }

    private static int count(String s, char c) {
        return (int) s.chars().filter(ch -> ch == c).count();
    }

    private static String firstGroup(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static List<String> strings(String text, String regex) {
        List<String> result = new ArrayList<>();
        Matcher m = Pattern.compile(regex).matcher(text);
        while (m.find()) {
            result.add(m.group(1));
        }
        return result;
    }

    private static String toSnake(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase();
    }

    private record MethodBlock(String declaringClass, String name, int line, String annotations, String body) {
    }
}
