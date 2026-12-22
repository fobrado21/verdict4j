package io.github.fobrado21.verdict4j.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.LongAdder;

/**
 * Stand-ins for a provider's models, as LangChain4j's providers are built: classes that answer in
 * {@code doChat}. A request's input tokens are the length of its messages' text, and every answer
 * has 7 output tokens. When the request offers tools and no tool has answered yet, the answer asks
 * for one, so {@code AiServices} makes a second call.
 *
 * <p>They keep the input tokens they reported, per system prompt, as a server's own counts would.
 */
final class FakeModels {

    /** The calls' callbacks come on these threads, as a provider's HTTP client gives them. */
    private static final ExecutorService CALLBACKS = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "fake-model-callback");
        thread.setDaemon(true);
        return thread;
    });

    final Map<String, LongAdder> inputTokens = new ConcurrentHashMap<>();
    final LongAdder calls = new LongAdder();

    /** The tokens reported for requests with this system prompt. */
    long inputTokens(String systemPrompt) {
        LongAdder sum = inputTokens.get(systemPrompt);
        return sum == null ? 0 : sum.sum();
    }

    ChatResponse answer(ChatRequest request) {
        if (request.messages().stream().anyMatch(m -> m instanceof UserMessage u && u.singleText().contains("fail"))) {
            throw new IllegalStateException("the model is down");
        }
        int input = 0;
        String system = "";
        boolean toolAnswered = false;
        for (ChatMessage message : request.messages()) {
            input += text(message).length();
            if (message instanceof SystemMessage s) {
                system = s.text();
            }
            toolAnswered |= message instanceof ToolExecutionResultMessage;
        }
        inputTokens.computeIfAbsent(system, s -> new LongAdder()).add(input);
        calls.increment();
        boolean asksForTool = request.toolSpecifications() != null && !request.toolSpecifications().isEmpty()
                && !toolAnswered;
        AiMessage message = asksForTool
                ? AiMessage.from(ToolExecutionRequest.builder().id("1").name("lookUp").arguments("{}").build())
                : AiMessage.from("answer");
        return ChatResponse.builder()
                .aiMessage(message)
                .tokenUsage(new TokenUsage(input, 7))
                .finishReason(asksForTool ? FinishReason.TOOL_EXECUTION : FinishReason.STOP)
                .build();
    }

    private static String text(ChatMessage message) {
        if (message instanceof SystemMessage s) {
            return s.text();
        }
        if (message instanceof UserMessage u) {
            return u.singleText();
        }
        if (message instanceof AiMessage a) {
            return a.text() == null ? "" : a.text();
        }
        if (message instanceof ToolExecutionResultMessage r) {
            return r.text();
        }
        return "";
    }

    /** A provider's chat model, with these listeners. */
    ChatModel chatModel(ChatModelListener... listeners) {
        return new Chat(this, List.of(listeners));
    }

    /** A provider's streaming model, with these listeners, answering on threads of its own. */
    StreamingChatModel streamingModel(ChatModelListener... listeners) {
        return new Streaming(this, List.of(listeners), false);
    }

    /** A streaming model that sends a token and never finishes: a stream nobody waited for. */
    StreamingChatModel unfinishedModel(ChatModelListener... listeners) {
        return new Streaming(this, List.of(listeners), true);
    }

    static class Chat implements ChatModel {

        private final FakeModels models;
        private final List<ChatModelListener> listeners;

        Chat(FakeModels models, List<ChatModelListener> listeners) {
            this.models = models;
            this.listeners = listeners;
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            return models.answer(request);
        }

        @Override
        public List<ChatModelListener> listeners() {
            return listeners;
        }
    }

    static class Streaming implements StreamingChatModel {

        private final FakeModels models;
        private final List<ChatModelListener> listeners;
        private final boolean unfinished;

        Streaming(FakeModels models, List<ChatModelListener> listeners, boolean unfinished) {
            this.models = models;
            this.listeners = listeners;
            this.unfinished = unfinished;
        }

        @Override
        public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
            CALLBACKS.execute(() -> {
                ChatResponse response;
                try {
                    response = models.answer(request);
                } catch (RuntimeException e) {
                    handler.onError(e);
                    return;
                }
                if (response.aiMessage().text() != null) {
                    handler.onPartialResponse(response.aiMessage().text());
                }
                if (!unfinished) {
                    handler.onCompleteResponse(response);
                }
            });
        }

        @Override
        public List<ChatModelListener> listeners() {
            return listeners;
        }
    }
}
