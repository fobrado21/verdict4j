package io.github.fobrado21.verdict4j;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * What the model calls of one run added up to. {@link RepeatedRuns} opens one on the run's thread,
 * and {@link PromptUnderTest#run} records each call into it. A call on another thread, or one that
 * doesn't go through a {@link PromptUnderTest}, isn't recorded: that keeps a judge's calls off the
 * version's bill, and leaves such a run "not measured" rather than free. It also knows the run's
 * place in the comparison, which is where a {@link ResponseCache} keeps its answers.
 */
final class RunMeter {

    private static final ThreadLocal<RunMeter> CURRENT = new ThreadLocal<>();

    /** Where time comes from; tests swap it for a clock they move themselves. */
    static volatile LongSupplier clock = System::nanoTime;

    private final String side;
    private final String caseKey;
    private final int run;
    private final ResponseCache cache;
    private final Map<List<Object>, Integer> asked = new HashMap<>();
    private int calls;
    private int cachedCalls;
    private long nanos;
    private long inputTokens;
    private long outputTokens;
    private double costUsd;
    private double newCostUsd;
    private boolean tokensKnown = true;
    private boolean costKnown = true;
    private RunMeter previous;

    private RunMeter(String side, String caseKey, int run, ResponseCache cache) {
        this.side = side;
        this.caseKey = caseKey;
        this.run = run;
        this.cache = cache;
    }

    /**
     * Opens a meter on this thread for one run; {@link #close} puts back what was there before.
     *
     * @param cache where answers are kept, or null for none
     */
    static RunMeter open(String side, String caseKey, int run, ResponseCache cache) {
        RunMeter meter = new RunMeter(side, caseKey, run, cache);
        meter.previous = CURRENT.get();
        CURRENT.set(meter);
        return meter;
    }

    String side() {
        return side;
    }

    ResponseCache cache() {
        return cache;
    }

    /** The cache slot of this call: the n-th time this run asks this model this request. */
    ResponseCache.Key slot(Model model, ModelRequest request) {
        int occurrence = asked.merge(List.of(model, request), 1, Integer::sum) - 1;
        return new ResponseCache.Key(model, side, caseKey, run, request.systemPrompt(), request.userMessage(),
                occurrence);
    }

    void close() {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    static RunMeter current() {
        return CURRENT.get();
    }

    static long now() {
        return clock.getAsLong();
    }

    /**
     * Records one call of the run on this thread, if a run is being measured here.
     *
     * @param fromCache whether the answer was kept from an earlier call, so it cost nothing now
     */
    static void record(long nanos, ModelResponse response, boolean fromCache) {
        RunMeter meter = CURRENT.get();
        if (meter == null) {
            return;
        }
        meter.calls++;
        meter.cachedCalls += fromCache ? 1 : 0;
        meter.nanos += nanos;
        // One call without a figure makes the run's figure unknown: a partial sum would look cheap.
        if (response.inputTokens().isPresent() && response.outputTokens().isPresent()) {
            meter.inputTokens += response.inputTokens().getAsLong();
            meter.outputTokens += response.outputTokens().getAsLong();
        } else {
            meter.tokensKnown = false;
        }
        if (response.costUsd().isPresent()) {
            meter.costUsd += response.costUsd().getAsDouble();
            meter.newCostUsd += fromCache ? 0 : response.costUsd().getAsDouble();
        } else {
            meter.costKnown = false;
        }
    }

    RunUsage usage() {
        return new RunUsage(calls, cachedCalls, nanos, inputTokens, outputTokens, costUsd, newCostUsd,
                calls > 0 && tokensKnown, calls > 0 && costKnown);
    }

    /**
     * One run's calls: how many and how many came from a cache, how long they took, their tokens and
     * cost when known, and what the new ones cost now.
     */
    record RunUsage(int calls, int cachedCalls, long nanos, long inputTokens, long outputTokens, double costUsd,
            double newCostUsd, boolean tokensKnown, boolean costKnown) {

        static final RunUsage NONE = new RunUsage(0, 0, 0, 0, 0, 0, 0, false, false);

        boolean timed() {
            return calls > 0;
        }

        /** Every call of the run came from a cache. */
        boolean fromCache() {
            return calls > 0 && cachedCalls == calls;
        }
    }
}
