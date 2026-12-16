package io.github.fobrado21.verdict4j.fake;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.Model;
import io.github.fobrado21.verdict4j.ModelRequest;
import io.github.fobrado21.verdict4j.ModelResponse;
import io.github.fobrado21.verdict4j.Price;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class FakeModelTest {

    // Pinned so CI on every JDK proves a seed gives the same answers. Examples and their printed
    // output depend on this; changing it needs a deliberate decision.
    @Test
    void aFixedSeedGivesTheSameAnswersEverywhere() {
        FakeModel model = FakeModel.of(42, 0.5);

        List<String> replies = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            replies.add(reply(model, "question " + (i % 4)));
        }

        assertEquals(GOLDEN, replies);
    }

    private static final List<String> GOLDEN = List.of(
            "wrong", "wrong", "wrong", "right", "wrong", "wrong",
            "wrong", "right", "wrong", "wrong", "wrong", "wrong");

    // The fake's answers depend on how often a request was asked, not on call order, so a parallel
    // comparison must give exactly the sequential verdict.
    @Test
    void aParallelComparisonGivesTheSameResultAsASequentialOne() {
        List<Case> cases = IntStream.range(0, 30)
                .mapToObj(i -> Case.of("q-" + i, "question " + i, Map.of()))
                .toList();

        ExperimentResult sequential = compareOn(cases, 1);
        ExperimentResult parallel = compareOn(cases, 8);

        assertEquals(sequential.comparison(), parallel.comparison());
    }

    private static ExperimentResult compareOn(List<Case> cases, int concurrency) {
        return Experiment.of(cases).withConcurrency(concurrency).compare(
                PromptUnderTest.of("Old prompt.", FakeModel.of(11, 0.6)),
                PromptUnderTest.of("New prompt.", FakeModel.of(12, 0.8)),
                (c, reply) -> check(reply.run(c.input())).contains(FakeModel.RIGHT));
    }

    @Test
    void passesAboutAsOftenAsConfigured() {
        FakeModel model = FakeModel.of(1, 0.7);

        int right = 0;
        for (int i = 0; i < 20_000; i++) {
            right += FakeModel.RIGHT.equals(reply(model, "input " + (i % 500))) ? 1 : 0;
        }

        // The standard error at 20,000 calls is about 0.003.
        double rate = right / 20_000.0;
        assertTrue(rate > 0.69 && rate < 0.71, "pass rate was " + rate);
    }

    @Test
    void theSameSeedGivesTheSameAnswers() {
        assertEquals(answers(FakeModel.of(5, 0.5)), answers(FakeModel.of(5, 0.5)));
    }

    @Test
    void differentSeedsGiveDifferentAnswers() {
        assertNotEquals(answers(FakeModel.of(5, 0.5)), answers(FakeModel.of(6, 0.5)));
    }

    @Test
    void askingTheSameThingAgainCanGiveADifferentAnswer() {
        FakeModel model = FakeModel.of(2, 0.5);

        List<String> replies = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            replies.add(reply(model, "same question"));
        }

        assertTrue(replies.contains(FakeModel.RIGHT) && replies.contains(FakeModel.WRONG), replies.toString());
    }

    // A prompt change is one model with two system prompts; their run noise must not be shared.
    @Test
    void twoSystemPromptsGetDifferentAnswersFromTheSameModel() {
        FakeModel model = FakeModel.of(9, 0.5);

        List<String> before = new ArrayList<>();
        List<String> after = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            before.add(model.generate(ModelRequest.of("Old prompt.", "question " + i)).text());
            after.add(model.generate(ModelRequest.of("New prompt.", "question " + i)).text());
        }

        assertNotEquals(before, after);
    }

    @Test
    void answersDoNotDependOnTheOrderOfCalls() {
        FakeModel forward = FakeModel.of(3, 0.5);
        FakeModel backward = FakeModel.of(3, 0.5);

        List<String> forwardA = new ArrayList<>();
        List<String> backwardA = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            forwardA.add(reply(forward, "a"));
            reply(forward, "b");
            reply(backward, "b");
            backwardA.add(reply(backward, "a"));
        }

        assertEquals(forwardA, backwardA);
    }

    @Test
    void passRatesOfZeroAndOneAreExact() {
        FakeModel never = FakeModel.of(4, 0.0);
        FakeModel always = FakeModel.of(4, 1.0);

        for (int i = 0; i < 1_000; i++) {
            assertEquals(FakeModel.WRONG, reply(never, "q" + i));
            assertEquals(FakeModel.RIGHT, reply(always, "q" + i));
        }
    }

    @Test
    void usesYourOwnAnswers() {
        FakeModel always = FakeModel.of(1, request -> 1.0,
                request -> "Order " + request.userMessage() + " ships today.", request -> "No idea.");
        FakeModel never = FakeModel.of(1, request -> 0.0,
                request -> "Order " + request.userMessage() + " ships today.", request -> "No idea.");

        assertEquals("Order 1234 ships today.", reply(always, "1234"));
        assertEquals("No idea.", reply(never, "1234"));
    }

    @Test
    void passRateByInputIsStableAndInRange() {
        var rate = FakeModel.passRateByInput(0.3, 0.9);

        for (int i = 0; i < 1_000; i++) {
            double value = rate.applyAsDouble(ModelRequest.of("", "case " + i));
            assertTrue(value >= 0.3 && value < 0.9, "got " + value);
            assertEquals(value, rate.applyAsDouble(ModelRequest.of("other prompt", "case " + i)));
        }
    }

    @Test
    void countsCalls() {
        FakeModel model = FakeModel.of(1, 0.5);

        for (int i = 0; i < 7; i++) {
            reply(model, "x");
        }

        assertEquals(7, model.calls());
    }

    @Test
    void refusesPassRatesOutsideZeroToOne() {
        assertThrows(IllegalArgumentException.class, () -> FakeModel.of(1, 1.2));
        assertThrows(IllegalArgumentException.class, () -> FakeModel.of(1, Double.NaN));
        FakeModel badFunction = FakeModel.of(1, request -> -0.1);
        assertThrows(IllegalArgumentException.class, () -> reply(badFunction, "x"));
    }

    private static List<String> answers(FakeModel model) {
        List<String> replies = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            replies.add(reply(model, "question " + (i % 10)));
        }
        return replies;
    }

    private static String reply(Model model, String input) {
        return model.generate(ModelRequest.of("Be helpful.", input)).text();
    }

    // Made-up counts, about one token per four characters, so cost can be tried without a real model.
    @Test
    void reportsMadeUpTokenCounts() {
        FakeModel fake = FakeModel.of(1, request -> 1.0, request -> "12345678", request -> "x");

        ModelResponse response = fake.generate(ModelRequest.of("abcd", "efghi"));

        assertEquals(OptionalLong.of(3), response.inputTokens(), "9 characters in");
        assertEquals(OptionalLong.of(2), response.outputTokens(), "8 characters out");
        assertEquals(OptionalLong.of(0),
                FakeModel.of(1, request -> 1.0, request -> "", request -> "").generate(ModelRequest.of("", "")).outputTokens());
    }

    @Test
    void aPricedFakeReportsWhatEachAnswerCost() {
        Model fake = FakeModel.of(1, request -> 1.0, request -> "12345678", request -> "x")
                .withPrice(Price.usdPerMillionTokens(1.0, 2.0));

        ModelResponse response = fake.generate(ModelRequest.of("abcd", "efghi"));

        assertEquals((3 * 1.0 + 2 * 2.0) / 1e6, response.costUsd().getAsDouble(), 1e-18);
    }

    // Use case 2 with prices: a smaller model at a fraction of the price. The cost per answer must
    // come out clearly lower, whatever the pass rates do.
    @Test
    void aPricedModelSwitchShowsWhatItSaves() {
        List<Case> cases = IntStream.range(0, 40)
                .mapToObj(i -> Case.of("order-" + i, "Where is order " + (4100 + i) + "?", Map.of()))
                .toList();
        Model large = FakeModel.of(9, request -> 0.93).withPrice(Price.usdPerMillionTokens(2.50, 10.00));
        Model small = FakeModel.of(10, request -> 0.91).withPrice(Price.usdPerMillionTokens(0.15, 0.60));

        ExperimentResult result = Experiment.of(cases).compare(
                PromptUnderTest.of("Repeat the order number.", large), PromptUnderTest.of("Repeat the order number.", small),
                (c, reply) -> check(reply.run(c.input())).contains(FakeModel.RIGHT));

        var cost = result.costUsd().orElseThrow();
        assertTrue(cost.candidate() < cost.baseline() * 0.1, cost.toString());
        assertTrue(cost.interval().upper() < 0, cost.toString());
        assertTrue(result.summary().contains("\ncost       $"), result.summary());
        assertTrue(result.summary().contains("\nspent      $"), result.summary());
    }
}
