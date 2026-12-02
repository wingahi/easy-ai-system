package com.wgh.rag.chat.service.prompt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import com.wgh.rag.llm.util.ResponseFormatSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 返回格式本地校验：
 * <ul>
 *   <li>JSON_OBJECT：允许剥离 Markdown 代码块围栏后解析，要求为 JSON 对象；</li>
 *   <li>JSON_SCHEMA：解析 JSON 并做本地 JSON Schema（Draft 2020-12）校验；</li>
 *   <li>TEXT：不校验。</li>
 * </ul>
 */
@Slf4j
@Component
public class ResponseFormatValidator {

    private static final Pattern FENCED = Pattern.compile("^\\s*```(?:json|JSON)?\\s*(.*?)\\s*```\\s*$", Pattern.DOTALL);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JsonSchemaFactory schemaFactory =
            JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    public record Result(boolean valid, String normalized, String error) {
        public static Result ok(String normalized) {
            return new Result(true, normalized, null);
        }

        public static Result fail(String error) {
            return new Result(false, null, error);
        }
    }

    public Result validate(String format, String schemaText, String content) {
        String normalizedFormat = ResponseFormatSupport.normalize(format);
        if (ResponseFormatSupport.TEXT.equals(normalizedFormat)) {
            return Result.ok(content);
        }
        if (content == null || content.isBlank()) {
            return Result.fail("返回内容为空，无法满足 " + normalizedFormat + " 格式");
        }
        String stripped = stripFence(content);
        JsonNode node;
        try {
            node = objectMapper.readTree(stripped);
        } catch (Exception e) {
            return Result.fail("返回内容不是合法 JSON：" + rootMessage(e));
        }
        if (node == null || !node.isObject()) {
            return Result.fail("返回内容不是 JSON 对象");
        }
        if (ResponseFormatSupport.JSON_OBJECT.equals(normalizedFormat)) {
            return Result.ok(stripped);
        }
        if (schemaText == null || schemaText.isBlank()) {
            return Result.fail("窗口配置为 JSON_SCHEMA 但缺少 response_schema");
        }
        try {
            JsonNode schemaNode = objectMapper.readTree(schemaText);
            JsonSchema schema = schemaFactory.getSchema(schemaNode);
            Set<ValidationMessage> errors = schema.validate(node);
            if (errors == null || errors.isEmpty()) {
                return Result.ok(stripped);
            }
            String detail = errors.stream().limit(3)
                    .map(ValidationMessage::getMessage)
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("不符合 response_schema");
            return Result.fail("返回内容不符合 JSON Schema：" + detail);
        } catch (Exception e) {
            return Result.fail("JSON Schema 校验失败：" + rootMessage(e));
        }
    }

    /** 剥离 ```json ... ``` / ``` ... ``` 围栏，便于兼容模型常见的代码块输出。 */
    static String stripFence(String content) {
        if (content == null) return null;
        Matcher matcher = FENCED.matcher(content);
        return matcher.matches() ? matcher.group(1).trim() : content.trim();
    }

    private static String rootMessage(Throwable e) {
        Throwable current = e;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
