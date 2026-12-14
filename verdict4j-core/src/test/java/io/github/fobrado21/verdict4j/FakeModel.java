package io.github.fobrado21.verdict4j;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * A model for tests, with noise you control. Each request has a pass rate, and each call returns
 * the right answer with that probability and the wrong one otherwise.
 *
 * <p>An answer depends only on the seed, the request and how many times that request was asked
 * before, never on the order of calls across requests. For a comparison, give the baseline and
 * the candidate different seeds, so their run noise is independent, and the same pass-rate
 * function, so case difficulty is shared the way it is with a real model.
 *
 * <p>Self-contained on purpose, so it can move to its own module later.
 */
final class FakeModel implements Model {

    static final String RIGHT = "right";
    static final String WRONG = "wrong";

    private final long seed;
    private final ToDoubleFunction<ModelRequest> passRate;
    private final Function<ModelRequest, String> rightAnswer;
    private final String wrongAnswer;
    private final ConcurrentHashMap<ModelRequest, AtomicLong> timesAsked = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    /** Answers {@link #RIGHT} or {@link #WRONG}. */
    FakeModel(long seed, ToDoubleFunction<ModelRequest> passRate) {
        this(seed, passRate, request -> RIGHT, WRONG);
    }

    FakeModel(long seed, ToDoubleFunction<ModelRequest> passRate, Function<ModelRequest, String> rightAnswer,
            String wrongAnswer) {
        this.seed = seed;
        this.passRate = passRate;
        this.rightAnswer = rightAnswer;
        this.wrongAnswer = wrongAnswer;
    }

    /** Always answers with the user message, so tests can see which case a score came from. */
    static FakeModel echo() {
        return new FakeModel(0, request -> 1.0, ModelRequest::userMessage, WRONG);
    }

    /** A pass rate in [min, max) that depends only on the user message, like a case's difficulty. */
    static ToDoubleFunction<ModelRequest> passRateByInput(double min, double max) {
        return request -> min + (max - min) * uniform(mix(request.userMessage().hashCode()));
    }

    @Override
    public ModelResponse generate(ModelRequest request) {
        calls.incrementAndGet();
        long asked = timesAsked.computeIfAbsent(request, r -> new AtomicLong()).getAndIncrement();
        double rate = passRate.applyAsDouble(request);
        if (!(rate >= 0 && rate <= 1)) {
            throw new IllegalStateException("pass rate must be within [0, 1], got " + rate);
        }
        long h = mix(seed + request.systemPrompt().hashCode());
        h = mix(h + request.userMessage().hashCode());
        h = mix(h + asked);
        return ModelResponse.of(uniform(h) < rate ? rightAnswer.apply(request) : wrongAnswer);
    }

    int calls() {
        return calls.get();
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
