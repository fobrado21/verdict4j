package io.github.fobrado21.verdict4j;

import java.util.Objects;

/**
 * A system prompt and the model it runs on: one version of a prompt-based feature. Two of these
 * with different prompts compare a prompt change; with different models, a model switch.
 */
public final class PromptUnderTest {

    private final String systemPrompt;
    private final Model model;

    private PromptUnderTest(String systemPrompt, Model model) {
        this.systemPrompt = systemPrompt;
        this.model = model;
    }

    public static PromptUnderTest of(String systemPrompt, Model model) {
        return new PromptUnderTest(Objects.requireNonNull(systemPrompt, "systemPrompt"),
                Objects.requireNonNull(model, "model"));
    }

    /**
     * Reads the system prompt from a UTF-8 file on the classpath, such as
     * {@code prompts/support.txt} under {@code src/test/resources}, as {@link PromptFile#read} does.
     * While a {@link GitBaseline} builds the baseline, the file is read as it was at the git ref instead.
     *
     * @throws IllegalArgumentException if the file isn't there or isn't valid UTF-8
     */
    public static PromptUnderTest fromResource(String resource, Model model) {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(model, "model");
        return of(PromptFile.read(resource), model);
    }

    /**
     * Sends {@code input} with this prompt and returns the model's answer.
     *
     * <p>During a comparison, each call is timed and its tokens and cost are added to the run it
     * belongs to, and with a {@link ResponseCache} the answer is kept for that run. Only calls made on
     * the run's own thread count; from another thread the run reads as not measured.
     */
    public String run(String input) {
        ModelRequest request = ModelRequest.of(systemPrompt, Objects.requireNonNull(input, "input"));
        RunMeter meter = RunMeter.current();
        ResponseCache cache = meter == null ? null : meter.cache();
        if (cache == null) {
            ResponseCache.Recorded call = call(model, request);
            RunMeter.record(call, call.response(), false, null);
            return call.response().text();
        }
        // The cache keeps what the model itself answered and prices it afterwards, so a new price
        // needs no new call.
        Model unpriced = PricedModel.unpriced(model);
        ResponseCache.Answer answer = cache.answer(meter.slot(cache.identity(model), request),
                () -> call(unpriced, request));
        ModelResponse response = PricedModel.priced(model, answer.recorded().response());
        RunMeter.record(answer.recorded(), response, answer.fromCache(), answer.notSaved());
        return response.text();
    }

    private static ResponseCache.Recorded call(Model model, ModelRequest request) {
        long start = RunMeter.now();
        ModelResponse response = model.generate(request);
        long nanos = RunMeter.now() - start;
        return ResponseCache.Recorded.now(Objects.requireNonNull(response, () -> model + " returned no response"), nanos);
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public Model model() {
        return model;
    }

    @Override
    public String toString() {
        String start = systemPrompt.length() > 40 ? systemPrompt.substring(0, 40) + "…" : systemPrompt;
        return "PromptUnderTest[" + start.replace("\n", " ") + "]";
    }
}
