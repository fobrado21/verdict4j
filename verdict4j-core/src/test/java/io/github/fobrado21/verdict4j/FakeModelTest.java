package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FakeModelTest {

    @Test
    void passesAboutAsOftenAsConfigured() {
        FakeModel model = new FakeModel(1, request -> 0.7);

        int right = 0;
        for (int i = 0; i < 20_000; i++) {
            right += isRight(model, "input " + (i % 500)) ? 1 : 0;
        }

        // The standard error at 20,000 calls is about 0.003.
        double rate = right / 20_000.0;
        assertTrue(rate > 0.69 && rate < 0.71, "pass rate was " + rate);
    }

    @Test
    void theSameSeedGivesTheSameAnswers() {
        assertEquals(answers(new FakeModel(5, request -> 0.5)), answers(new FakeModel(5, request -> 0.5)));
    }

    @Test
    void differentSeedsGiveDifferentAnswers() {
        assertNotEquals(answers(new FakeModel(5, request -> 0.5)), answers(new FakeModel(6, request -> 0.5)));
    }

    @Test
    void askingTheSameThingAgainCanGiveADifferentAnswer() {
        FakeModel model = new FakeModel(2, request -> 0.5);

        List<String> replies = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            replies.add(reply(model, "same question"));
        }

        assertTrue(replies.contains(FakeModel.RIGHT) && replies.contains(FakeModel.WRONG), replies.toString());
    }

    // A prompt change is one model with two system prompts; their run noise must not be shared.
    @Test
    void twoSystemPromptsGetDifferentAnswersFromTheSameModel() {
        FakeModel model = new FakeModel(9, request -> 0.5);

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
        FakeModel forward = new FakeModel(3, request -> 0.5);
        FakeModel backward = new FakeModel(3, request -> 0.5);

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
        FakeModel never = new FakeModel(4, request -> 0.0);
        FakeModel always = new FakeModel(4, request -> 1.0);

        for (int i = 0; i < 1_000; i++) {
            assertEquals(FakeModel.WRONG, reply(never, "q" + i));
            assertEquals(FakeModel.RIGHT, reply(always, "q" + i));
        }
    }

    @Test
    void passRateByInputIsStableAndInRange() {
        var rate = FakeModel.passRateByInput(0.3, 0.9);

        for (int i = 0; i < 1_000; i++) {
            ModelRequest request = ModelRequest.of("", "case " + i);
            double value = rate.applyAsDouble(request);
            assertTrue(value >= 0.3 && value < 0.9, "got " + value);
            assertEquals(value, rate.applyAsDouble(ModelRequest.of("", "case " + i)));
        }
    }

    @Test
    void echoRepliesWithTheUserMessage() {
        assertEquals("order 1234", reply(FakeModel.echo(), "order 1234"));
    }

    @Test
    void countsCalls() {
        FakeModel model = new FakeModel(1, request -> 0.5);

        for (int i = 0; i < 7; i++) {
            reply(model, "x");
        }

        assertEquals(7, model.calls());
    }

    @Test
    void refusesPassRatesOutsideZeroToOne() {
        FakeModel model = new FakeModel(1, request -> 1.2);

        assertThrows(IllegalStateException.class, () -> reply(model, "x"));
    }

    private static List<String> answers(FakeModel model) {
        List<String> replies = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            replies.add(reply(model, "question " + (i % 10)));
        }
        return replies;
    }

    private static boolean isRight(FakeModel model, String input) {
        return FakeModel.RIGHT.equals(reply(model, input));
    }

    private static String reply(Model model, String input) {
        return model.generate(ModelRequest.of("Be helpful.", input)).text();
    }
}
