package com.wgh.rag.controller.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wgh.rag.chat.entity.ChatWindow;
import com.wgh.rag.chat.service.ChatWindowService;
import com.wgh.rag.chat.service.RagChatService;
import com.wgh.rag.controller.publicaccess.openai.OpenAiCompatController;
import com.wgh.rag.llm.entity.LlmModel;
import com.wgh.rag.llm.service.LlmModelService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpenAiCompatControllerResponseFormatTest {

    @Mock
    private ChatWindowService windowService;
    @Mock
    private RagChatService ragChatService;
    @Mock
    private LlmModelService llmModelService;

    private OpenAiCompatController controller() {
        return new OpenAiCompatController(windowService, ragChatService, new ObjectMapper(), llmModelService);
    }

    private ChatWindow windowWithProvider(String provider) {
        ChatWindow window = new ChatWindow();
        window.setId(44L);
        window.setStatus(1);
        window.setLlmModelId(1L);
        LlmModel model = new LlmModel();
        model.setProvider(provider);
        when(llmModelService.getChatModel(1L)).thenReturn(model);
        return window;
    }

    @Test
    void explicitJsonSchemaOnDashScopeReturns400() {
        ChatWindow window = windowWithProvider("DASHSCOPE");
        when(windowService.getVisible(44L)).thenReturn(window);

        Map<String, Object> body = Map.of(
                "model", "wgh-window-44",
                "messages", List.of(Map.of("role", "user", "content", "hi")),
                "response_format", Map.of("type", "json_schema",
                        "json_schema", Map.of("name", "out", "schema", Map.of("type", "object"))));

        ResponseEntity<?> response = controller().chatCompletions(body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(String.valueOf(response.getBody())).isNotBlank();
    }
}
