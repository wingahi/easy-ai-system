package com.wgh.rag.chat.service;

import com.wgh.rag.chat.entity.ChatWindow;
import com.wgh.rag.chat.mapper.ChatMessageMapper;
import com.wgh.rag.chat.mapper.ChatSessionMapper;
import com.wgh.rag.chat.mapper.ChatWindowMapper;
import com.wgh.rag.common.exception.BusinessException;
import com.wgh.rag.workflow.service.WorkflowService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ChatWindowServiceResponseFormatTest {

    @Mock
    private ChatWindowMapper windowMapper;
    @Mock
    private ChatSessionMapper sessionMapper;
    @Mock
    private ChatMessageMapper messageMapper;
    @Mock
    private WorkflowService workflowService;

    private ChatWindowService service() {
        return new ChatWindowService(windowMapper, sessionMapper, messageMapper, workflowService);
    }

    private ChatWindow window(String format, String schema) {
        ChatWindow window = new ChatWindow();
        window.setName("w");
        window.setLlmModelId(1L);
        window.setResponseFormat(format);
        window.setResponseSchema(schema);
        window.setVisibility("PRIVATE");
        return window;
    }

    @Test
    void rejectsUnknownFormat() {
        ChatWindow window = window("XML", null);
        BusinessException e = catchThrowableOfType(() -> service().create(window), BusinessException.class);
        assertThat(e.getMessage()).contains("response_format");
    }

    @Test
    void requiresSchemaForJsonSchema() {
        BusinessException e = catchThrowableOfType(
                () -> service().create(window("JSON_SCHEMA", "  ")), BusinessException.class);
        assertThat(e.getMessage()).contains("response_schema");
    }

    @Test
    void rejectsExternalRef() {
        String schema = "{\"type\":\"object\",\"properties\":{\"x\":{\"$ref\":\"https://evil/schema.json\"}}}";
        BusinessException e = catchThrowableOfType(
                () -> service().create(window("JSON_SCHEMA", schema)), BusinessException.class);
        assertThat(e.getMessage()).contains("$ref");
    }

    @Test
    void defaultsToTextAndAcceptsValidSchema() {
        ChatWindow text = window(null, null);
        service().create(text);
        assertThat(text.getResponseFormat()).isEqualTo("TEXT");
        assertThat(text.getResponseSchema()).isNull();

        ChatWindow schemaWindow = window("JSON_SCHEMA",
                "{\"type\":\"object\",\"properties\":{\"ruleId\":{\"type\":\"string\"}},\"required\":[\"ruleId\"]}");
        service().create(schemaWindow);
        assertThat(schemaWindow.getResponseFormat()).isEqualTo("JSON_SCHEMA");
        assertThat(schemaWindow.getResponseSchemaName()).isEqualTo("wgh.output");
        verify(windowMapper, org.mockito.Mockito.atLeastOnce())
                .insert(org.mockito.ArgumentMatchers.any(ChatWindow.class));
    }
}
