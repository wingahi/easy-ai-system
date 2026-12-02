package com.wgh.rag.llm.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ResponseFormatSupportTest {

    @Test
    void normalizeFallsBackToText() {
        assertThat(ResponseFormatSupport.normalize(null)).isEqualTo(ResponseFormatSupport.TEXT);
        assertThat(ResponseFormatSupport.normalize(" ")).isEqualTo(ResponseFormatSupport.TEXT);
        assertThat(ResponseFormatSupport.normalize("unknown")).isEqualTo(ResponseFormatSupport.TEXT);
        assertThat(ResponseFormatSupport.normalize("json_object")).isEqualTo(ResponseFormatSupport.JSON_OBJECT);
    }

    @Test
    void isValidRejectsUnknownEnum() {
        assertThat(ResponseFormatSupport.isValid("TEXT")).isTrue();
        assertThat(ResponseFormatSupport.isValid("JSON_SCHEMA")).isTrue();
        assertThat(ResponseFormatSupport.isValid("XML")).isFalse();
    }

    @Test
    void dashScopeDegradesSchemaToJsonObject() {
        assertThat(ResponseFormatSupport.degradeIfUnsupported("DASHSCOPE", ResponseFormatSupport.JSON_SCHEMA))
                .isEqualTo(ResponseFormatSupport.JSON_OBJECT);
        assertThat(ResponseFormatSupport.degradeIfUnsupported("DASHSCOPE", ResponseFormatSupport.JSON_OBJECT))
                .isEqualTo(ResponseFormatSupport.JSON_OBJECT);
        assertThat(ResponseFormatSupport.degradeIfUnsupported("OPENAI", ResponseFormatSupport.JSON_SCHEMA))
                .isEqualTo(ResponseFormatSupport.JSON_SCHEMA);
    }
}
