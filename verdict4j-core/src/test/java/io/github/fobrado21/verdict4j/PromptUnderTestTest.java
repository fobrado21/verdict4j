package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptUnderTestTest {

    @Test
    void sendsTheSystemPromptAndTheInput() {
        List<ModelRequest> requests = new ArrayList<>();
        Model model = request -> {
            requests.add(request);
            return ModelResponse.of("Order 1234 ships today.");
        };

        String answer = PromptUnderTest.of("Answer briefly.", model).run("Where is order 1234?");

        assertEquals("Order 1234 ships today.", answer);
        assertEquals(List.of(ModelRequest.of("Answer briefly.", "Where is order 1234?")), requests);
    }

    @Test
    void readsThePromptFromTheClasspath() {
        PromptUnderTest prompt = PromptUnderTest.fromResource("prompts/support.txt", request -> ModelResponse.of("x"));

        assertEquals("You answer questions about orders. Be brief.\n", prompt.systemPrompt());
    }

    @Test
    void dropsAByteOrderMark() {
        PromptUnderTest prompt = PromptUnderTest.fromResource("/prompts/with-bom.txt", request -> ModelResponse.of("x"));

        assertEquals("Héllo.\n", prompt.systemPrompt());
    }

    @Test
    void saysWhereItLookedForAMissingPrompt() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> PromptUnderTest.fromResource("prompts/missing.txt", request -> ModelResponse.of("x")));

        assertEquals("prompt prompts/missing.txt isn't on the classpath; put it under src/test/resources or src/main/resources",
                failure.getMessage());
    }

    @Test
    void refusesMissingArguments() {
        Model model = request -> ModelResponse.of("x");

        assertThrows(NullPointerException.class, () -> PromptUnderTest.of(null, model));
        assertThrows(NullPointerException.class, () -> PromptUnderTest.of("p", null));
        assertThrows(NullPointerException.class, () -> PromptUnderTest.of("p", model).run(null));
    }
}
