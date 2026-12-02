package com.wgh.rag.chat.service.prompt;

import com.wgh.rag.chat.entity.ChatWindow;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChatPromptAssemblerResponseFormatTest {

    private ChatWindow window(String format, String schema) {
        ChatWindow window = new ChatWindow();
        window.setResponseFormat(format);
        window.setResponseSchema(schema);
        return window;
    }

    @Test
    void textAddsNoConstraint() {
        StringBuilder sb = new StringBuilder("base\n");
        ChatPromptAssembler.appendResponseFormatInstruction(sb, window("TEXT", null));
        assertThat(sb.toString()).isEqualTo("base\n");
    }

    @Test
    void jsonObjectConstrainsOutputAndCitation() {
        StringBuilder sb = new StringBuilder();
        ChatPromptAssembler.appendResponseFormatInstruction(sb, window("JSON_OBJECT", null));
        assertThat(sb.toString())
                .contains("只输出一个合法的 JSON 对象")
                .contains("[S1]")
                .contains("字符串字段");
    }

    @Test
    void jsonSchemaEmbedsSchemaText() {
        String schema = "{\"type\":\"object\",\"required\":[\"ruleId\"]}";
        StringBuilder sb = new StringBuilder();
        ChatPromptAssembler.appendResponseFormatInstruction(sb, window("JSON_SCHEMA", schema));
        assertThat(sb.toString())
                .contains(schema)
                .contains("JSON Schema")
                .contains("[S1]");
    }
}
