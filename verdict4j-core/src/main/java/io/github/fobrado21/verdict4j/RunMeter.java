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
    private int judgeCalls;
    private double judgeCostUsd;
    private boolean judgeCostKnown = true;
    private int scoredTwice;
    private int sameScoreTwice;
    private String session;
    private boolean mixedSessions;
    private long earliestReplayedMillis = Long.MAX_VALUE;
    private int unsavedCalls;
    private String unsavedReason;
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

    /** Which run of its case this is, from 1. */
    int run() {
        return run;
    }

    ResponseCache cache() {
        return cache;
    }

    /**
     * The cache slot of this call: the n-th time this run asks this model this request.
     *
     * @param model what the cache knows the model by: see {@link ResponseCache#identity}
     */
    ResponseCache.Key slot(Object model, ModelRequest request) {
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
     * @param recorded the answer as asked, with its time and session
     * @param response the answer with its price applied
     * @param fromCache whether the answer was kept from an earlier call, so it cost nothing now
     * @param notSaved why a new answer wasn't kept on disk, or null
     */
    static void record(ResponseCache.Recorded recorded, ModelResponse response, boolean fromCache, String notSaved) {
        RunMeter meter = CURRENT.get();
        if (meter == null) {
            return;
        }
        meter.calls++;
        meter.cachedCalls += fromCache ? 1 : 0;
        meter.nanos += recorded.nanos();
        if (meter.session == null) {
            meter.session = recorded.session();
        } else if (!meter.session.equals(recorded.session())) {
            meter.mixedSessions = true;
        }
        if (fromCache && !recorded.session().equals(ResponseCache.session)) {
            meter.earliestReplayedMillis = Math.min(meter.earliestReplayedMillis, recorded.recordedAtMillis());
        }
        if (notSaved != null) {
            meter.unsavedCalls++;
            if (meter.unsavedReason == null) {
                meter.unsavedReason = notSaved;
            }
        }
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

    /** Records one of a {@link Judge}'s calls: the evaluation's cost, kept apart from the version's. */
    static void recordJudge(long nanos, ModelResponse response) {
        RunMeter meter = CURRENT.get();
        if (meter == null) {
            return;
        }
        meter.judgeCalls++;
        if (response.costUsd().isPresent()) {
            meter.judgeCostUsd += response.costUsd().getAsDouble();
        } else {
            meter.judgeCostKnown = false;
        }
    }

    /** Records a {@link Judge}'s two scores for the same answer. */
    void recordAgreement(int first, int second) {
        scoredTwice++;
        sameScoreTwice += first == second ? 1 : 0;
    }

    RunUsage usage() {
        return new RunUsage(calls, cachedCalls, nanos, inputTokens, outputTokens, costUsd, newCostUsd,
                calls > 0 && tokensKnown, calls > 0 && costKnown,
                judgeCalls, judgeCostUsd, judgeCalls == 0 || judgeCostKnown, scoredTwice, sameScoreTwice,
                session, mixedSessions, earliestReplayedMillis, unsavedCalls, unsavedReason);
    }

    /**
     * One run's calls: how many and how many came from a cache, how long they took, their tokens and
     * cost when known, and what the new ones cost now. Then the judge's calls, and what the cache
     * did: the session the answers were asked in (null without a call), whether they came from
     * several, when the oldest one replayed from an earlier session was asked, and how many new
     * answers weren't saved, with the first reason.
     */
    record RunUsage(int calls, int cachedCalls, long nanos, long inputTokens, long outputTokens, double costUsd,
            double newCostUsd, boolean tokensKnown, boolean costKnown,
            int judgeCalls, double judgeCostUsd, boolean judgeCostKnown, int scoredTwice, int sameScoreTwice,
            String session, boolean mixedSessions, long earliestReplayedMillis, int unsavedCalls, String unsavedReason) {

        static final RunUsage NONE = new RunUsage(0, 0, 0, 0, 0, 0, 0, false, false, 0, 0, true, 0, 0,
                null, false, Long.MAX_VALUE, 0, null);

        boolean timed() {
            return calls > 0;
        }

        /** Every call of the run came from a cache. */
        boolean fromCache() {
            return calls > 0 && cachedCalls == calls;
        }
    }
}
