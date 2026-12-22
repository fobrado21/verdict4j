package io.github.fobrado21.verdict4j.langchain4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.TokenStream;
import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.Change;
import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.Price;
import io.github.fobrado21.verdict4j.internal.Calls;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class MeteredChatModelsTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "question " + i, Map.of()))
            .toList();

    private static final String SHORT = "short";
    private static final String LONGER = "a longer prompt";

    /** The app's assistant, as it calls its model through AiServices. */
    interface Assistant {
        String chat(String question);
    }

    interface StreamingAssistant {
        TokenStream chat(String question);
    }

    /** The tool the model asks for once per answer, so every answer takes two calls. */
    static class LookUp {
        @Tool("Looks the answer up")
        String lookUp() {
            return "found it";
        }
    }

    private static Assistant assistant(ChatModel model, String system) {
        return AiServices.builder(Assistant.class)
                .chatModel(model)
                .tools(new LookUp())
                .systemMessageProvider(memoryId -> system)
                .build();
    }

    private static StreamingAssistant streamingAssistant(StreamingChatModel model, String system, boolean tools) {
        AiServices<StreamingAssistant> builder = AiServices.builder(StreamingAssistant.class)
                .streamingChatModel(model)
                .systemMessageProvider(memoryId -> system);
        if (tools) {
            builder.tools(new LookUp());
        }
        return builder.build();
    }

    // As an app waits for a streamed answer: until its last callback. `then` runs after the answer is
    // handed over, still on the callback, as an app's own code would.
    private static String ask(StreamingAssistant assistant, String question, Runnable then) throws Exception {
        CompletableFuture<String> answer = new CompletableFuture<>();
        assistant.chat(question)
                .onPartialResponse(token -> {})
                .onCompleteResponse(response -> {
                    answer.complete(response.aiMessage().text());
                    then.run();
                })
                .onError(answer::completeExceptionally)
                .start();
        return answer.get(10, TimeUnit.SECONDS);
    }

    // Lets the run that was waiting end first: a figure recorded after the app's callback is lost.
    private static void dawdle() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Each side's input tokens per answer as the model reported them: what verdict4j should say. */
    private static void assertTokensAsReported(FakeModels models, ExperimentResult result, int runs) {
        Change input = result.inputTokens().orElseThrow(() -> new AssertionError(result.summary()));
        double answers = CASES.size() * runs;
        assertEquals(models.inputTokens(SHORT) / answers, input.baseline(), 1e-9, result.summary());
        assertEquals(models.inputTokens(LONGER) / answers, input.candidate(), 1e-9, result.summary());
    }

    @Test
    void theListenerMeasuresEachCall() {
        FakeModels models = new FakeModels();
        ChatModel model = models.chatModel(MeteredChatModels.listener());

        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare(SHORT, LONGER,
                (c, system) -> model.chat(SystemMessage.from(system), UserMessage.from(c.input())));

        assertEquals(10, result.inputTokens().orElseThrow().difference(), 1e-9, "10 more characters");
        assertEquals(7, result.outputTokens().orElseThrow().candidate(), 1e-9);
        assertEquals(Optional.empty(), result.costUsd(), "no price, no cost");
    }

    // chat(String) gives the app only the text, but the listener hears the whole response.
    @Test
    void everyEntryPointIsMeasured() {
        FakeModels models = new FakeModels();
        ChatModel model = models.chatModel(MeteredChatModels.listener());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("a", "bb",
                (c, prefix) -> model.chat(prefix + c.input()));

        assertEquals(1, result.inputTokens().orElseThrow().difference(), 1e-9);
    }

    @Test
    void withAPriceItMeasuresTheCost() {
        FakeModels models = new FakeModels();
        ChatModel model = models.chatModel(MeteredChatModels.listener(Price.usdPerMillionTokens(1.0, 2.0)));

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(SHORT, LONGER,
                (c, system) -> model.chat(SystemMessage.from(system), UserMessage.from(c.input())));

        assertEquals(10 * 1.0 / 1e6, result.costUsd().orElseThrow().difference(), 1e-15);
    }

    // AiServices calls the model once per round trip, on the run's thread: each call counts once.
    @Test
    void aToolLoopCountsEveryCall() {
        FakeModels models = new FakeModels();
        ChatModel model = models.chatModel(MeteredChatModels.listener());

        ExperimentResult result = Experiment.of(CASES).withRuns(2).withConcurrency(2).compare(SHORT, LONGER,
                (c, system) -> assistant(model, system).chat(c.input()));

        assertEquals(CASES.size() * 2 * 2 * 2, models.calls.sum(), "two calls an answer");
        assertTokensAsReported(models, result, 2);
    }

    // LangChain4j tells its listeners before the app's callback, so the figures are in before the app
    // can end the run. A later LangChain4j that changed that order would fail here.
    @Test
    void aStreamedAnswerIsMeasuredBeforeTheAppHearsOfIt() {
        FakeModels models = new FakeModels();
        StreamingChatModel model = models.streamingModel(MeteredChatModels.listener());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(SHORT, LONGER,
                (c, system) -> ask(streamingAssistant(model, system, false), c.input(),
                        MeteredChatModelsTest::dawdle));

        assertTokensAsReported(models, result, 1);
    }

    // The tool loop's second call is made from the first one's callback, on the model's thread.
    // Bound, it counts for its run; at concurrency 2, two runs' loops go on at once.
    @Test
    void aStreamedToolLoopCountsEveryCallOnceBound() {
        FakeModels models = new FakeModels();
        StreamingChatModel model = MeteredChatModels.of(models.streamingModel(MeteredChatModels.listener()));

        ExperimentResult result = Experiment.of(CASES).withRuns(2).withConcurrency(2).compare(SHORT, LONGER,
                (c, system) -> ask(streamingAssistant(model, system, true), c.input(), () -> {}));

        assertEquals(CASES.size() * 2 * 2 * 2, models.calls.sum(), "two calls an answer");
        // The listener measured; the wrapper only bound. Counted twice, these would double.
        assertTokensAsReported(models, result, 2);
    }

    // Why the wrapper: unbound, the second call could belong to any run going on, so none of them can
    // say what it cost.
    @Test
    void unboundAStreamedToolLoopReadsAsNotMeasured() {
        FakeModels models = new FakeModels();
        StreamingChatModel model = models.streamingModel(MeteredChatModels.listener());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(SHORT, LONGER,
                (c, system) -> ask(streamingAssistant(model, system, true), c.input(), () -> {}));

        assertEquals(Optional.empty(), result.inputTokens());
        // No run has figures, and the summary says why rather than nothing.
        assertTrue(result.summary().contains("\ntokens     not measured: 40 of 40 runs came without token counts"),
                result.summary());
    }

    // A model the app didn't build gets no listener: the wrapper measures it, and records each call
    // before the app hears of it.
    @Test
    void withoutAListenerTheWrapperMeasures() {
        FakeModels models = new FakeModels();
        StreamingChatModel model = MeteredChatModels.of(models.streamingModel(), Price.usdPerMillionTokens(1.0, 2.0));

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(SHORT, LONGER,
                (c, system) -> ask(streamingAssistant(model, system, true), c.input(),
                        MeteredChatModelsTest::dawdle));

        assertTokensAsReported(models, result, 1);
        assertEquals(14, result.outputTokens().orElseThrow().baseline(), 1e-9, "7 a call, two calls an answer");
        assertTrue(result.costUsd().isPresent(), result.summary());
    }

    @Test
    void wrappedOnce() {
        StreamingChatModel model = MeteredChatModels.of(new FakeModels().streamingModel());

        assertSame(model, MeteredChatModels.of(model));
    }

    // A call made on a thread no run is bound to could belong to any run going on.
    @Test
    void aCallNoRunIsBoundToLeavesTheRunsGoingOnUnmeasured() {
        FakeModels models = new FakeModels();
        ChatModel model = models.chatModel(MeteredChatModels.listener());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(SHORT, LONGER, (c, system) -> {
            model.chat(SystemMessage.from(system), UserMessage.from(c.input()));
            if (system.equals(LONGER) && c.id().equals("c-3")) {
                Thread elsewhere = new Thread(() -> model.chat("from another thread"));
                elsewhere.start();
                elsewhere.join();
            }
        });

        assertEquals(Optional.empty(), result.inputTokens());
    }

    @Test
    void outsideAComparisonTheModelJustAnswers() {
        FakeModels models = new FakeModels();

        assertEquals("answer", models.chatModel(MeteredChatModels.listener()).chat("hello"));
        assertEquals("answer", assistant(models.chatModel(MeteredChatModels.listener()), SHORT).chat("hello"));
    }

    // The app may catch a failed call and go on: its time was spent, and nothing says what it cost.
    @Test
    void aCallThatFailsLeavesItsRunUnmeasured() {
        FakeModels models = new FakeModels();
        ChatModel model = models.chatModel(MeteredChatModels.listener());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(SHORT, LONGER, (c, system) -> {
            model.chat(SystemMessage.from(system), UserMessage.from(c.input()));
            if (system.equals(SHORT) && c.id().equals("c-9")) {
                try {
                    model.chat("this will fail");
                } catch (RuntimeException e) {
                    // The app goes on.
                }
            }
        });

        assertEquals(Optional.empty(), result.inputTokens());
        assertEquals(Optional.empty(), result.latencySeconds());
    }

    @Test
    void aStreamThatFailsLeavesItsRunUnmeasured() {
        FakeModels models = new FakeModels();
        StreamingChatModel model = MeteredChatModels.of(models.streamingModel());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(SHORT, LONGER, (c, system) -> {
            String question = system.equals(SHORT) && c.id().equals("c-9") ? "this will fail" : c.input();
            try {
                ask(streamingAssistant(model, system, false), question, () -> {});
            } catch (Exception e) {
                // The app goes on.
            }
        });

        assertEquals(Optional.empty(), result.inputTokens());
    }

    // A stream the run didn't wait for: its figures never came, so the run's are unknown rather than
    // smaller. Here a listener started the call; the run ended with it still going.
    @Test
    void aStreamTheRunDidntWaitForLeavesItUnmeasured() {
        FakeModels models = new FakeModels();
        StreamingChatModel finished = models.streamingModel(MeteredChatModels.listener());
        StreamingChatModel unfinished = models.unfinishedModel(MeteredChatModels.listener());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(SHORT, LONGER, (c, system) -> {
            ask(streamingAssistant(finished, system, false), c.input(), () -> {});
            if (system.equals(LONGER) && c.id().equals("c-4")) {
                streamingAssistant(unfinished, system, false).chat(c.input()).onPartialResponse(token -> {})
                        .onCompleteResponse(response -> {}).onError(e -> {}).start();
            }
        });

        assertEquals(Optional.empty(), result.inputTokens());
    }

    // Every method of the model, those of a later LangChain4j included, reaches the model itself.
    @Test
    void everyMethodOfTheModelReachesIt() throws Exception {
        List<Method> reached = new CopyOnWriteArrayList<>();
        StreamingChatModel recording = recording(StreamingChatModel.class, (method, args) -> reached.add(method));
        StreamingChatModel model = MeteredChatModels.of(recording);

        for (Method method : StreamingChatModel.class.getMethods()) {
            method.invoke(model, arguments(method));
        }

        assertTrue(new HashSet<>(reached).containsAll(Arrays.asList(StreamingChatModel.class.getMethods())),
                "reached " + reached);
    }

    // Every callback, those of a later LangChain4j included (thinking, tool calls), reaches the app's
    // handler, with the call's run bound, though it comes on another thread.
    @Test
    void everyCallbackReachesTheAppsHandlerInItsRun() {
        Set<Method> reached = ConcurrentHashMap.newKeySet();
        List<Object> runs = new CopyOnWriteArrayList<>();
        List<Object> expected = new CopyOnWriteArrayList<>();
        StreamingChatResponseHandler recording = recording(StreamingChatResponseHandler.class, (method, args) -> {
            reached.add(method);
            runs.add(Calls.current());
        });

        Experiment.of(CASES).withRuns(1).compare("a", "b", (c, version) -> {
            if (version.equals("a") && c.id().equals("c-0")) {
                Calls.Run run = Calls.current();
                expected.add(run);
                StreamingChatResponseHandler bound = BoundStreamingChatModel.Handler.bind(recording, run, null, null);
                Thread callback = new Thread(() -> {
                    for (Method method : StreamingChatResponseHandler.class.getMethods()) {
                        try {
                            method.invoke(bound, arguments(method));
                        } catch (ReflectiveOperationException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                });
                callback.start();
                callback.join();
            }
        });

        assertEquals(Set.of(StreamingChatResponseHandler.class.getMethods()), reached);
        assertTrue(runs.stream().allMatch(run -> run == expected.get(0)), "bound to the call's run: " + runs);
    }

    @Test
    void zeroAndMissingCountsAreTakenAsTheyCame() {
        ChatResponse none = ChatResponse.builder().aiMessage(AiMessage.from("a")).build();
        assertEquals(null, MeteringListener.tokens(none));
        assertEquals(null, MeteringListener.tokens(null));
        assertEquals(null, MeteringListener.tokens(withUsage(null, 3)));
        assertEquals(List.of(0L, 0L), List.of(MeteringListener.tokens(withUsage(0, 0))));
        assertEquals(List.of(12L, 3L), List.of(MeteringListener.tokens(withUsage(12, 3))));
    }

    private static ChatResponse withUsage(Integer input, Integer output) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.from("a"))
                .tokenUsage(new TokenUsage(input, output))
                .build();
    }

    /** A stand-in for {@code type} that tells {@code seen} of every call. */
    @SuppressWarnings("unchecked")
    private static <T> T recording(Class<T> type, BiConsumer<Method, Object[]> seen) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return BoundStreamingChatModel.objectMethod(proxy, method, args, "recording");
            }
            seen.accept(method, args);
            return null;
        });
    }

    // Nulls, but a handler where the method takes one.
    private static Object[] arguments(Method method) {
        Object[] args = new Object[method.getParameterCount()];
        Class<?>[] types = method.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (types[i] == StreamingChatResponseHandler.class) {
                args[i] = recording(StreamingChatResponseHandler.class, (m, a) -> {});
            }
        }
        return args;
    }
}
