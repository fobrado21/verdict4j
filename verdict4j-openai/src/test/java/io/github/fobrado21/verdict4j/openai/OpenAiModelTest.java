package io.github.fobrado21.verdict4j.openai;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.ModelRequest;
import io.github.fobrado21.verdict4j.ModelResponse;
import io.github.fobrado21.verdict4j.Price;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import io.github.fobrado21.verdict4j.RunFailedException;
import io.github.fobrado21.verdict4j.Verdict;
import io.github.fobrado21.verdict4j.openai.LocalOpenAiServer.Reply;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Runs the real OpenAI SDK against {@link LocalOpenAiServer}, so nothing leaves the machine. */
class OpenAiModelTest {

    @Test
    void sendsTheSystemPromptAndTheInputAsChatMessages() {
        try (var server = new LocalOpenAiServer(request -> Reply.content("Order 4101 ships today."))) {
            String answer = OpenAiModel.of(server.client(0), "test-model")
                    .generate(ModelRequest.of("Answer briefly.", "Where is order 4101?")).text();

            assertEquals("Order 4101 ships today.", answer);
            LocalOpenAiServer.Request request = server.requests().get(0);
            assertEquals("/v1/chat/completions", request.path());
            assertEquals("Bearer test-key", request.authorization());
            assertEquals("test-model", request.body().get("model").asText());
            JsonNode messages = request.body().get("messages");
            assertEquals(2, messages.size());
            assertEquals("system", messages.get(0).get("role").asText());
            assertEquals("Answer briefly.", messages.get(0).get("content").asText());
            assertEquals("user", messages.get(1).get("role").asText());
            assertEquals("Where is order 4101?", messages.get(1).get("content").asText());
        }
    }

    @Test
    void leavesOutAnEmptySystemPrompt() {
        try (var server = new LocalOpenAiServer(request -> Reply.content("hi"))) {
            OpenAiModel.of(server.client(0), "test-model").generate(ModelRequest.of("", "hello"));

            JsonNode messages = server.requests().get(0).body().get("messages");
            assertEquals(1, messages.size());
            assertEquals("user", messages.get(0).get("role").asText());
        }
    }

    // A refusal is how the model answered, so checks should fail it like any other wrong answer.
    @Test
    void aRefusalIsTheAnswer() {
        try (var server = new LocalOpenAiServer(request -> Reply.refusal("I can't help with that."))) {
            String answer = OpenAiModel.of(server.client(0), "test-model").generate(ModelRequest.of("", "x")).text();

            assertEquals("I can't help with that.", answer);
        }
    }

    // Compatible servers (a local model, say) often leave out fields OpenAI always sends.
    @Test
    void readsAMinimalReplyFromACompatibleServer() {
        try (var server = new LocalOpenAiServer(request -> Reply.minimal("Order 4101 ships today."))) {
            String answer = OpenAiModel.of(server.client(0), "local").generate(ModelRequest.of("", "x")).text();

            assertEquals("Order 4101 ships today.", answer);
        }
    }

    @Test
    void reportsTheTokensTheServerCounted() {
        try (var server = new LocalOpenAiServer(request -> Reply.content("Order 4101 ships today."))) {
            ModelResponse response = OpenAiModel.of(server.client(0), "test-model").generate(ModelRequest.of("", "x"));

            assertEquals(OptionalLong.of(10), response.inputTokens());
            assertEquals(OptionalLong.of(5), response.outputTokens());
            assertEquals(OptionalDouble.empty(), response.costUsd(), "no price was given");
        }
    }

    // Compatible servers may send no usage, or only part of it. Unknown must never read as 0.
    @Test
    void leavesTheTokensUnknownWithoutAFullCount() {
        String noCompletionTokens = "{\"prompt_tokens\": 10, \"total_tokens\": 10}";
        for (Reply reply : List.of(Reply.minimal("ok"), Reply.withUsage("ok", null), Reply.withUsage("ok", noCompletionTokens))) {
            try (var server = new LocalOpenAiServer(request -> reply)) {
                ModelResponse response = OpenAiModel.of(server.client(0), "local").generate(ModelRequest.of("", "x"));

                assertEquals("ok", response.text());
                assertEquals(OptionalLong.empty(), response.inputTokens(), reply.body());
                assertEquals(OptionalLong.empty(), response.outputTokens(), reply.body());
            }
        }
    }

    @Test
    void aPricedOpenAiModelReportsWhatEachAnswerCost() {
        String usage = "{\"prompt_tokens\": 1200, \"completion_tokens\": 300, \"total_tokens\": 1500}";
        try (var server = new LocalOpenAiServer(request -> Reply.withUsage("ok", usage))) {
            ModelResponse response = OpenAiModel.of(server.client(0), "test-model")
                    .withPrice(Price.usdPerMillionTokens(0.15, 0.60))
                    .generate(ModelRequest.of("", "x"));

            assertEquals(1200 * 0.15 / 1e6 + 300 * 0.60 / 1e6, response.costUsd().getAsDouble(), 1e-18);
        }
    }

    // An empty reply is an answer: checks fail it, so it scores 0 rather than stopping the run.
    @Test
    void noContentIsAnEmptyAnswer() {
        try (var server = new LocalOpenAiServer(request -> Reply.content(null))) {
            assertEquals("", OpenAiModel.of(server.client(0), "test-model").generate(ModelRequest.of("", "x")).text());
        }
    }

    // Use case 4, a settings change: the same model with a different temperature, say.
    @Test
    void appliesSettingsToEveryCall() {
        try (var server = new LocalOpenAiServer(request -> Reply.content("ok"))) {
            OpenAiModel model = OpenAiModel.of(server.client(0), "test-model")
                    .withSettings(params -> params.temperature(0.2))
                    .withSettings(params -> params.maxCompletionTokens(50L));

            model.generate(ModelRequest.of("", "a"));
            model.generate(ModelRequest.of("", "b"));

            for (LocalOpenAiServer.Request request : server.requests()) {
                assertEquals(0.2, request.body().get("temperature").asDouble());
                assertEquals(50, request.body().get("max_completion_tokens").asInt());
            }
        }
    }

    @Test
    void settingsMakeANewModelAndLeaveTheOldOneAlone() {
        try (var server = new LocalOpenAiServer(request -> Reply.content("ok"))) {
            OpenAiModel plain = OpenAiModel.of(server.client(0), "test-model");
            plain.withSettings(params -> params.temperature(0.2));

            plain.generate(ModelRequest.of("", "a"));

            assertFalse(server.requests().get(0).body().has("temperature"));
        }
    }

    // verdict4j doesn't retry on its own; the SDK's retries (on by default) handle rate limits.
    @Test
    void theSdkRetriesARateLimit() {
        AtomicInteger calls = new AtomicInteger();
        try (var server = new LocalOpenAiServer(
                request -> calls.incrementAndGet() == 1 ? Reply.rateLimited() : Reply.content("ok"))) {
            String answer = OpenAiModel.of(server.client(2), "test-model").generate(ModelRequest.of("", "x")).text();

            assertEquals("ok", answer);
            assertEquals(2, server.requests().size());
        }
    }

    @Test
    void aCallThatStillFailsThrows() {
        try (var server = new LocalOpenAiServer(request -> Reply.error(500))) {
            OpenAiModel model = OpenAiModel.of(server.client(0), "test-model");

            assertThrows(RuntimeException.class, () -> model.generate(ModelRequest.of("", "x")));
        }
    }

    // The whole chain with the real SDK: a prompt change that makes the model repeat the number.
    @Test
    void worksInAComparison() {
        List<Case> cases = IntStream.range(0, 12)
                .mapToObj(i -> Case.of("order-" + i, "Where is order " + (4100 + i) + "?",
                        Map.of("orderNumber", String.valueOf(4100 + i))))
                .toList();
        try (var server = new LocalOpenAiServer(request -> {
            JsonNode messages = request.body().get("messages");
            String system = messages.get(0).get("content").asText();
            String input = messages.get(1).get("content").asText();
            return Reply.content(system.contains("repeat") ? "Order " + input.replaceAll("\\D", "") + " ships today."
                    : "Your order ships today.");
        })) {
            OpenAiModel model = OpenAiModel.of(server.client(0), "test-model");

            ExperimentResult result = Experiment.of(cases).withRuns(2).compare(
                    PromptUnderTest.of("Answer briefly.", model),
                    PromptUnderTest.of("Answer briefly and repeat the order number.", model),
                    (c, reply) -> check(reply.run(c.input())).contains(c.expected("orderNumber")));

            assertEquals(Verdict.BETTER, result.comparison().verdict());
            assertEquals(48, server.requests().size());
        }
    }

    // One OpenAiModel shared by parallel runs: the SDK's client is thread-safe, and so is ours.
    @Test
    void worksWithParallelCalls() {
        List<Case> cases = IntStream.range(0, 12)
                .mapToObj(i -> Case.of("order-" + i, "Where is order " + (4100 + i) + "?",
                        Map.of("orderNumber", String.valueOf(4100 + i))))
                .toList();
        try (var server = new LocalOpenAiServer(request -> {
            String input = request.body().get("messages").get(1).get("content").asText();
            return Reply.content("Order " + input.replaceAll("\\D", "") + " ships today.");
        }, Duration.ofMillis(50))) {
            OpenAiModel model = OpenAiModel.of(server.client(0), "test-model");

            ExperimentResult result = Experiment.of(cases).withRuns(2).withConcurrency(6).compare(
                    PromptUnderTest.of("a", model), PromptUnderTest.of("b", model),
                    (c, reply) -> check(reply.run(c.input())).contains(c.expected("orderNumber")));

            // Proof the calls really overlapped through the SDK, not just that they all arrived.
            assertTrue(server.peakInFlight() > 1, "at most " + server.peakInFlight() + " request at once");
            System.out.println("peak requests in flight: " + server.peakInFlight());
            assertEquals(48, server.requests().size());
            assertEquals(1.0, result.comparison().baselineMean());
            assertEquals(1.0, result.comparison().candidateMean());
        }
    }

    // The SDK's OkHttp client blocks in a socket read, which an interrupt doesn't end (seen in a
    // thread dump: interrupted, still reading). So at concurrency 1 a run timeout ends the
    // comparison only once the call returns, at the latest at the SDK's own timeout; the README
    // says so. It's still reported as the timeout, never scored, and the interrupt doesn't outlive it.
    @Test
    void atConcurrencyOneARunTimeoutWaitsForTheSdkToReturn() {
        List<Case> cases = IntStream.range(0, 10)
                .mapToObj(i -> Case.of("c-" + i, "input " + i, Map.of()))
                .toList();
        try (var server = new LocalOpenAiServer(request -> Reply.content("late"), Duration.ofMillis(1_500))) {
            OpenAiModel model = OpenAiModel.of(server.client(0), "test-model");
            model.generate(ModelRequest.of("warm", "up")); // so the timed call is past connecting
            long start = System.nanoTime();

            RunFailedException failure = assertThrows(RunFailedException.class, () -> Experiment.of(cases).withRuns(1)
                    .withRunTimeout(Duration.ofMillis(300))
                    .compare(PromptUnderTest.of("a", model), PromptUnderTest.of("b", model),
                            (c, reply) -> reply.run(c.input())));

            long millis = (System.nanoTime() - start) / 1_000_000;
            assertEquals("baseline run 1 of 1 for case \"c-0\" took longer than 300 ms, the run timeout, so the "
                    + "comparison stopped", failure.getMessage());
            assertTrue(millis >= 1_200, "the call gave way to the interrupt after " + millis + " ms: update the README");
            assertFalse(Thread.interrupted(), "the timeout's interrupt outlived the run");
        }
    }

    // A failed call that the SDK gave up on must stop the comparison, never count as a wrong answer.
    @Test
    void aFailedCallStopsAComparison() {
        List<Case> cases = IntStream.range(0, 10)
                .mapToObj(i -> Case.of("c-" + i, "input " + i, Map.of()))
                .toList();
        try (var server = new LocalOpenAiServer(request -> Reply.error(503))) {
            OpenAiModel model = OpenAiModel.of(server.client(0), "test-model");

            assertThrows(RunFailedException.class, () -> Experiment.of(cases).compare(
                    PromptUnderTest.of("a", model), PromptUnderTest.of("b", model),
                    (c, reply) -> reply.run(c.input())));
        }
    }

    @Test
    void refusesMissingArguments() {
        assertThrows(NullPointerException.class, () -> OpenAiModel.of(null, "m"));
        try (var server = new LocalOpenAiServer(request -> Reply.content("ok"))) {
            assertThrows(NullPointerException.class, () -> OpenAiModel.of(server.client(0), null));
            assertThrows(IllegalArgumentException.class, () -> OpenAiModel.of(server.client(0), " "));
            assertThrows(NullPointerException.class, () -> OpenAiModel.of(server.client(0), "m").withSettings(null));
        }
    }
}
