package com.wgh.rag.chat.service.flow;

import com.wgh.rag.chat.constant.ChatEvents;
import com.wgh.rag.chat.service.stream.ChatEventPublisher;
import com.wgh.rag.execution.event.ExecutionStreamSink;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 返回格式校验失败终态：必须下发错误、关闭事件流并执行本轮收口，
 * 避免 SSE 连接等待超时、无产出时跳过即时退款。
 */
class ChatAnswerStreamerFormatFailureTest {

    private final ChatAnswerStreamer streamer =
            new ChatAnswerStreamer(null, null, null, null, null, null, null, null, null);

    @Test
    @DisplayName("格式失败：下发 error、关闭事件流并执行收口")
    void failResponseFormat_emitsErrorCompletesStreamAndClosesTurn() {
        RecordingSink sink = new RecordingSink();
        AtomicInteger completions = new AtomicInteger();
        ChatTurnContext ctx = context(sink, completions);

        streamer.failResponseFormat(ctx, "缺少 ruleId");

        assertThat(sink.eventNames).containsExactly(ChatEvents.ERROR);
        assertThat(sink.completed).isTrue();
        assertThat(sink.failures).isEmpty();
        assertThat(completions).hasValue(1);
    }

    @Test
    @DisplayName("格式失败：收口幂等，后续再次收口不重复结算/退款")
    void failResponseFormat_closesTurnOnlyOnce() {
        RecordingSink sink = new RecordingSink();
        AtomicInteger completions = new AtomicInteger();
        ChatTurnContext ctx = context(sink, completions);

        streamer.failResponseFormat(ctx, "缺少 ruleId");
        ctx.completeTurn();

        assertThat(completions).hasValue(1);
    }

    @Test
    @DisplayName("格式失败：错误事件写出失败时仍关闭事件流并收口")
    void failResponseFormat_completesEvenWhenErrorWriteFails() {
        ThrowingSink sink = new ThrowingSink();
        AtomicInteger completions = new AtomicInteger();
        ChatTurnContext ctx = context(sink, completions);

        streamer.failResponseFormat(ctx, "缺少 ruleId");

        assertThat(sink.completed).isTrue();
        assertThat(completions).hasValue(1);
    }

    private ChatTurnContext context(ExecutionStreamSink sink, AtomicInteger completions) {
        return ChatTurnContext.builder()
                .events(new ChatEventPublisher(sink))
                .responseFormat("JSON_SCHEMA")
                .completionHook(completions::incrementAndGet)
                .build();
    }

    private static final class RecordingSink implements ExecutionStreamSink {
        private final List<String> eventNames = new ArrayList<>();
        private final List<Throwable> failures = new ArrayList<>();
        private boolean completed;

        @Override
        public void emit(String type, Object payload) {
            eventNames.add(type);
        }

        @Override
        public void complete() {
            completed = true;
        }

        @Override
        public void fail(Throwable error) {
            failures.add(error);
        }
    }

    private static final class ThrowingSink implements ExecutionStreamSink {
        private boolean completed;

        @Override
        public void emit(String type, Object payload) throws IOException {
            throw new IOException("客户端已断开");
        }

        @Override
        public void complete() {
            completed = true;
        }
    }
}
