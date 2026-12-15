package io.github.fobrado21.verdict4j.openai;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.fobrado21.verdict4j.ModelRequest;
import org.junit.jupiter.api.Test;

/**
 * One real call, to check the module against the live API. Skipped unless you opt in, because it
 * costs money and needs the network:
 *
 * <pre>
 * VERDICT4J_LIVE_TESTS=true OPENAI_API_KEY=... VERDICT4J_OPENAI_MODEL=... ./mvnw verify
 * </pre>
 *
 * <p>Set {@code OPENAI_BASE_URL} too to try an OpenAI-compatible server, such as a local model.
 */
class OpenAiLiveTest {

    @Test
    void answersARealCall() {
        assumeTrue("true".equals(System.getenv("VERDICT4J_LIVE_TESTS")), "live tests are off");
        String model = System.getenv("VERDICT4J_OPENAI_MODEL");
        assumeTrue(model != null && !model.isBlank(), "VERDICT4J_OPENAI_MODEL isn't set");

        String answer = OpenAiModel.fromEnv(model)
                .generate(ModelRequest.of("Reply with one word only.", "Say pong.")).text();

        // Only that a real call goes through and comes back with text. One answer says nothing about
        // the model's quality: the first run, on a small local model, answered "Ping".
        System.out.println("live answer from " + model + ": " + answer);
        assertFalse(answer.isBlank(), "the model returned an empty answer");
    }
}
