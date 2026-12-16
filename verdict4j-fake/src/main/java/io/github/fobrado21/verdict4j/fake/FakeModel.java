package io.github.fobrado21.verdict4j.fake;

import io.github.fobrado21.verdict4j.Model;
import io.github.fobrado21.verdict4j.ModelRequest;
import io.github.fobrado21.verdict4j.ModelResponse;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * A stand-in for a real model, with noise you control. Use it to try verdict4j without an API key,
 * or to test your own code without network calls.
 *
 * <p>Each request has a pass rate. Every call answers right with that probability and wrong
 * otherwise, so asking the same thing twice can give different answers, as with a real model.
 *
 * <p>An answer depends only on the seed, the request and how many times this fake was asked that
 * request before. Runs can be reproduced, and the order of calls doesn't matter. Give the baseline
 * and the candidate different seeds: with the same seed their answers move together, and the
 * comparison looks more certain than it should. One fake given two different system prompts
 * already behaves like two independent versions.
 *
 * <p>Answers come with made-up token counts, about one token per four characters of the request
 * and of the answer, so cost can be tried with {@link Model#withPrice} before paying for a model.
 *
 * <p>Thread-safe.
 */
public final class FakeModel implements Model {

    /** The default right answer. */
    public static final String RIGHT = "right";

    /** The default wrong answer. */
    public static final String WRONG = "wrong";

    private final long seed;
    private final ToDoubleFunction<ModelRequest> passRate;
    private final Function<ModelRequest, String> rightAnswer;
    private final Function<ModelRequest, String> wrongAnswer;
    private final ConcurrentHashMap<ModelRequest, AtomicLong> timesAsked = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    private FakeModel(long seed, ToDoubleFunction<ModelRequest> passRate,
            Function<ModelRequest, String> rightAnswer, Function<ModelRequest, String> wrongAnswer) {
        this.seed = seed;
        this.passRate = Objects.requireNonNull(passRate, "passRate");
        this.rightAnswer = Objects.requireNonNull(rightAnswer, "rightAnswer");
        this.wrongAnswer = Objects.requireNonNull(wrongAnswer, "wrongAnswer");
    }

    /** Passes every request at the same rate and answers {@link #RIGHT} or {@link #WRONG}. */
    public static FakeModel of(long seed, double passRate) {
        checkRate(passRate);
        return of(seed, request -> passRate);
    }

    /**
     * Passes each request at its own rate, which plays the part of how hard the case is. Answers
     * {@link #RIGHT} or {@link #WRONG}.
     */
    public static FakeModel of(long seed, ToDoubleFunction<ModelRequest> passRate) {
        return of(seed, passRate, request -> RIGHT, request -> WRONG);
    }

    /** Like {@link #of(long, ToDoubleFunction)}, with your own right and wrong answers. */
    public static FakeModel of(long seed, ToDoubleFunction<ModelRequest> passRate,
            Function<ModelRequest, String> rightAnswer, Function<ModelRequest, String> wrongAnswer) {
        return new FakeModel(seed, passRate, rightAnswer, wrongAnswer);
    }

    @Override
    public ModelResponse generate(ModelRequest request) {
        calls.incrementAndGet();
        long asked = timesAsked.computeIfAbsent(request, r -> new AtomicLong()).getAndIncrement();
        double rate = passRate.applyAsDouble(request);
        checkRate(rate);
        long h = mix(seed + request.systemPrompt().hashCode());
        h = mix(h + request.userMessage().hashCode());
        h = mix(h + asked);
        boolean right = uniform(h) < rate;
        String answer = right ? rightAnswer.apply(request) : wrongAnswer.apply(request);
        return ModelResponse.of(answer,
                tokens(request.systemPrompt().length() + request.userMessage().length()), tokens(answer.length()));
    }

    // Roughly how English text splits into tokens; real tokenizers differ by model.
    private static long tokens(long characters) {
        return (characters + 3) / 4;
    }

    int calls() {
        return calls.get();
    }

    /** A pass rate in [min, max) that depends only on the user message, like a case's difficulty. */
    static ToDoubleFunction<ModelRequest> passRateByInput(double min, double max) {
        return request -> min + (max - min) * uniform(mix(request.userMessage().hashCode()));
    }

    private static void checkRate(double rate) {
        if (!(rate >= 0 && rate <= 1)) {
            throw new IllegalArgumentException("pass rate must be within [0, 1], got " + rate);
        }
    }

    private static double uniform(long bits) {
        return (bits >>> 11) * 0x1.0p-53;
    }

    // One SplitMix64 step, used as a hash.
    private static long mix(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
