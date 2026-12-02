package com.wgh.rag.chat.service.prompt;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ResponseFormatValidatorTest {

    private final ResponseFormatValidator validator = new ResponseFormatValidator();

    @Test
    void textAlwaysValid() {
        assertThat(validator.validate("TEXT", null, "任意文本").valid()).isTrue();
    }

    @Test
    void jsonObjectAcceptsFencedContent() {
        ResponseFormatValidator.Result result =
                validator.validate("JSON_OBJECT", null, "```json\n{\"a\":1}\n```");
        assertThat(result.valid()).isTrue();
        assertThat(result.normalized()).isEqualTo("{\"a\":1}");
    }

    @Test
    void jsonObjectRejectsMarkdownProse() {
        ResponseFormatValidator.Result result =
                validator.validate("JSON_OBJECT", null, "## 判定结果\n命中规则");
        assertThat(result.valid()).isFalse();
        assertThat(result.error()).contains("JSON");
    }

    @Test
    void jsonSchemaValidatesRequiredFields() {
        String schema = "{\"type\":\"object\",\"required\":[\"ruleId\"],\"properties\":{\"ruleId\":{\"type\":\"string\"}}}";
        assertThat(validator.validate("JSON_SCHEMA", schema, "{\"ruleId\":\"COM-01\"}").valid()).isTrue();
        ResponseFormatValidator.Result invalid = validator.validate("JSON_SCHEMA", schema, "{\"score\":1}");
        assertThat(invalid.valid()).isFalse();
        assertThat(invalid.error()).contains("Schema");
    }
}
