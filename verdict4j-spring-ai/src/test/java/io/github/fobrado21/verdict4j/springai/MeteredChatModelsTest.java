package io.github.fobrado21.verdict4j.springai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.Change;
import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.Price;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;

class MeteredChatModelsTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "question " + i, Map.of()))
            .toList();

    /**
     * A provider's model, as Spring AI ships them: a class, not just the interface. Its input tokens
     * are the prompt's length in characters, so a longer system prompt costs more on every call.
     */
    public static class CountingChatModel implements ChatModel {

        final int outputTokens;
        final boolean reportsUsage;

        public CountingChatModel() {
            this(7, true);
        }

        CountingChatModel(int outputTokens, boolean reportsUsage) {
            this.outputTokens = outputTokens;
            this.reportsUsage = reportsUsage;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            int input = prompt.getInstructions().stream().mapToInt(message -> message.getText().length()).sum();
            Usage usage = reportsUsage ? new DefaultUsage(input, outputTokens) : new EmptyUsage();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))),
                    ChatResponseMetadata.builder().usage(usage).build());
        }
    }

    // As an app's ChatClient calls its model: through call(Prompt).
    private static String ask(ChatModel model, String system, Case c) {
        return ChatClient.create(model).prompt().system(system).user(c.input()).call().content();
    }

    @Test
    void measuresTheTokensOfEachCallThroughAChatClient() {
        ChatModel model = MeteredChatModels.of(new CountingChatModel());

        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare("short", "a longer prompt",
                (c, system) -> ask(model, system, c));

        Change input = result.inputTokens().orElseThrow();
        assertEquals(10, input.difference(), 1e-9, "the longer prompt has 10 more characters");
        assertEquals(7, result.outputTokens().orElseThrow().candidate(), 1e-9);
        assertEquals(Optional.empty(), result.costUsd(), "no price, no cost");
    }

    @Test
    void withAPriceItMeasuresTheCost() {
        Price price = Price.usdPerMillionTokens(1.0, 2.0);
        ChatModel model = MeteredChatModels.of(new CountingChatModel(), price);

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("short", "a longer prompt",
                (c, system) -> ask(model, system, c));

        assertEquals(10 * 1.0 / 1e6, result.costUsd().orElseThrow().difference(), 1e-15);
    }

    // So an app that asks for its provider's class still gets one.
    @Test
    void keepsTheModelsClass() {
        ChatModel model = MeteredChatModels.of(new CountingChatModel());

        assertInstanceOf(CountingChatModel.class, model);
        assertSame(model, MeteredChatModels.of(model), "measured once, not twice");
    }

    // Spring AI reports a missing count as 0: that must read as unknown, never as free.
    @Test
    void aResponseWithoutUsageLeavesTheTokensUnknown() {
        ChatModel model = MeteredChatModels.of(new CountingChatModel(7, false), Price.usdPerMillionTokens(1, 2));

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("a", "b", (c, system) -> ask(model, system, c));

        assertEquals(Optional.empty(), result.inputTokens());
        assertEquals(Optional.empty(), result.costUsd());
        assertFalse(result.summary().contains("tokens in"), result.summary());
    }

    @Test
    void zeroInputTokensReadAsUnknown() {
        assertEquals(null, Metering.tokens(response(new DefaultUsage(0, 0))));
        assertEquals(null, Metering.tokens(response(new DefaultUsage(null, null))));
        assertEquals(null, Metering.tokens(response(new EmptyUsage())));
        assertEquals(null, Metering.tokens(null));
        assertEquals(List.of(12L, 0L), List.of(Metering.tokens(response(new DefaultUsage(12, 0)))));
    }

    // call(String) reaches call(Prompt) inside the model, past the proxy, so it can't be measured:
    // the run reads as not measured, rather than cheaper.
    @Test
    void aCallThatCantBeMeasuredLeavesItsRunUnmeasured() {
        ChatModel model = MeteredChatModels.of(new CountingChatModel());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("a", "b", (c, system) -> {
            ask(model, system, c);
            if (system.equals("b") && c.id().equals("c-4")) {
                model.call("and one more");
            }
        });

        assertEquals(Optional.empty(), result.inputTokens());
        assertEquals(Optional.empty(), result.latencySeconds());
    }

    // A call on another thread could belong to any run going on.
    @Test
    void aCallOnAnotherThreadLeavesTheRunUnmeasured() {
        ChatModel model = MeteredChatModels.of(new CountingChatModel());

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("a", "b", (c, system) -> {
            ask(model, system, c);
            if (c.id().equals("c-9")) {
                Thread elsewhere = new Thread(() -> ask(model, system, c));
                elsewhere.start();
                elsewhere.join();
            }
        });

        assertEquals(Optional.empty(), result.inputTokens());
    }

    // Everything but the calls goes straight to the model, so the comparison runs on the app's own
    // settings. Newer Spring AI adds methods (getOptions() in 2.1); the proxy forwards those too.
    @Test
    void passesEverythingElseToTheModel() {
        ChatOptions options = ChatOptions.builder().model("m").temperature(0.3).build();
        ChatModel model = MeteredChatModels.of(new CountingChatModel() {
            @Override
            public ChatOptions getDefaultOptions() {
                return options;
            }
        });

        assertSame(options, model.getDefaultOptions());
    }

    @Test
    void outsideAComparisonTheModelIsUntouched() {
        ChatModel model = MeteredChatModels.of(new CountingChatModel());

        assertEquals("answer", ask(model, "a", CASES.get(0)));
        assertEquals("answer", model.call("hello"));
    }

    // --- Spring wiring ------------------------------------------------------------------------------

    @Configuration(proxyBeanMethods = false)
    @Import(MeteredChatModels.class)
    static class App {
        @Bean
        CountingChatModel chatModel() {
            return new CountingChatModel();
        }
    }

    @Test
    void importedItMeasuresEveryChatModelBeanAndKeepsItsType() {
        try (AnnotationConfigApplicationContext context = context(Map.of())) {
            CountingChatModel model = context.getBean(CountingChatModel.class);
            ChatModel asInterface = context.getBean(ChatModel.class);

            assertSame(model, asInterface);
            assertTrue(Metering.on(model));
            ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("short", "a longer prompt",
                    (c, system) -> ask(model, system, c));
            assertEquals(10, result.inputTokens().orElseThrow().difference(), 1e-9);
            assertEquals(Optional.empty(), result.costUsd());
        }
    }

    @Test
    void thePriceComesFromTheProperties() {
        try (AnnotationConfigApplicationContext context = context(
                Map.of("verdict4j.price.input", "1.0", "verdict4j.price.output", "2.0"))) {
            ChatModel model = context.getBean(ChatModel.class);

            ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("short", "a longer prompt",
                    (c, system) -> ask(model, system, c));

            assertEquals(10 * 1.0 / 1e6, result.costUsd().orElseThrow().difference(), 1e-15);
        }
    }

    @Test
    void halfAPriceIsAConfigurationError() {
        BeanCreationException e = assertThrows(BeanCreationException.class,
                () -> context(Map.of("verdict4j.price.input", "1.0")).close());

        assertTrue(rootMessage(e).startsWith("set both verdict4j.price.input and verdict4j.price.output"), rootMessage(e));
        assertFalse(rootMessage(e).isEmpty());
    }

    private static AnnotationConfigApplicationContext context(Map<String, Object> properties) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
        context.register(App.class);
        context.refresh();
        return context;
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage();
    }

    private static ChatResponse response(Usage usage) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("x"))),
                ChatResponseMetadata.builder().usage(usage).build());
    }
}
