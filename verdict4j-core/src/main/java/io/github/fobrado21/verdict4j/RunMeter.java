package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.internal.Calls;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * What the model calls of one run added up to. {@link RepeatedRuns} opens one on the run's thread,
 * and {@link PromptUnderTest#run} records each call into it, as do the framework adapters through
 * {@link Calls}. A call on another thread, or one that goes through neither, isn't recorded: that
 * keeps a judge's calls off the version's bill, and leaves such a run "not measured" rather than
 * free. It also knows the run's place in the comparison, which is where a {@link ResponseCache}
 * keeps its answers.
 *
 * <p>An adapter may record from a framework's own thread, so recording and reading take the lock,
 * and once the run has closed, recording does nothing.
 */
final class RunMeter implements Calls.Run {

    private static final ThreadLocal<RunMeter> CURRENT = new ThreadLocal<>();
    /** Every run going on, on any thread: where a call no run is bound to could belong. */
    private static final Set<RunMeter> OPEN = ConcurrentHashMap.newKeySet();

    static {
        Calls.register(new Calls.Access() {
            @Override
            public Calls.Run current() {
                return CURRENT.get();
            }

            @Override
            public void unattributed() {
                OPEN.forEach(RunMeter::recordUnmeasured);
            }

            @Override
            public long now() {
                return RunMeter.now();
            }
        });
    }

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
    private boolean timeKnown = true;
    private boolean tokensKnown = true;
    private boolean costKnown = true;
    private boolean closed;
    /** Calls an adapter started and hasn't ended: a stream still coming. */
    private int inFlight;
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
        OPEN.add(meter);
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
        synchronized (this) {
            if (inFlight > 0) {
                // Their figures never came: the run's are unknown, not a partial sum.
                calls += inFlight;
                timeKnown = false;
                tokensKnown = false;
                costKnown = false;
            }
            closed = true;
        }
        OPEN.remove(this);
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
        if (meter != null) {
            meter.add(recorded, response, fromCache, notSaved);
        }
    }

    private synchronized void add(ResponseCache.Recorded recorded, ModelResponse response, boolean fromCache,
            String notSaved) {
        if (closed) {
            return;
        }
        calls++;
        cachedCalls += fromCache ? 1 : 0;
        nanos += recorded.nanos();
        session(recorded.session());
        if (fromCache && !recorded.session().equals(ResponseCache.session)) {
            earliestReplayedMillis = Math.min(earliestReplayedMillis, recorded.recordedAtMillis());
        }
        if (notSaved != null) {
            unsavedCalls++;
            if (unsavedReason == null) {
                unsavedReason = notSaved;
            }
        }
        // One call without a figure makes the run's figure unknown: a partial sum would look cheap.
        if (response.inputTokens().isPresent() && response.outputTokens().isPresent()) {
            inputTokens += response.inputTokens().getAsLong();
            outputTokens += response.outputTokens().getAsLong();
        } else {
            tokensKnown = false;
        }
        if (response.costUsd().isPresent()) {
            costUsd += response.costUsd().getAsDouble();
            newCostUsd += fromCache ? 0 : response.costUsd().getAsDouble();
        } else {
            costKnown = false;
        }
    }

    // A call made now, through an adapter: never from a cache.
    @Override
    public synchronized void record(long nanos, Long inputTokens, Long outputTokens, Double costUsd) {
        if (closed) {
            return;
        }
        calls++;
        this.nanos += nanos;
        session(ResponseCache.session);
        if (inputTokens != null && outputTokens != null) {
            this.inputTokens += inputTokens;
            this.outputTokens += outputTokens;
        } else {
            tokensKnown = false;
        }
        if (costUsd != null) {
            this.costUsd += costUsd;
            newCostUsd += costUsd;
        } else {
            costKnown = false;
        }
    }

    @Override
    public synchronized void recordUnmeasured() {
        if (closed) {
            return;
        }
        calls++;
        timeKnown = false;
        tokensKnown = false;
        costKnown = false;
    }

    @Override
    public void bind(Runnable task) {
        RunMeter before = CURRENT.get();
        CURRENT.set(this);
        try {
            task.run();
        } finally {
            if (before == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(before);
            }
        }
    }

    @Override
    public Calls.Call start() {
        long start = now();
        synchronized (this) {
            if (!closed) {
                inFlight++;
            }
        }
        return new Calls.Call() {
            private boolean ended;

            @Override
            public void end(Long inputTokens, Long outputTokens, Double costUsd) {
                long nanos = now() - start;
                synchronized (RunMeter.this) {
                    if (firstEndWhileOpen()) {
                        record(nanos, inputTokens, outputTokens, costUsd);
                    }
                }
            }

            @Override
            public void endUnmeasured() {
                synchronized (RunMeter.this) {
                    if (firstEndWhileOpen()) {
                        recordUnmeasured();
                    }
                }
            }

            // Whether this is the call's first end, while the run is still open. Under the run's lock.
            private boolean firstEndWhileOpen() {
                if (ended || closed) {
                    ended = true;
                    return false;
                }
                ended = true;
                inFlight--;
                return true;
            }
        };
    }

    private void session(String session) {
        if (this.session == null) {
            this.session = session;
        } else if (!this.session.equals(session)) {
            mixedSessions = true;
        }
    }

    /** Records one of a {@link Judge}'s calls: the evaluation's cost, kept apart from the version's. */
    static void recordJudge(long nanos, ModelResponse response) {
        RunMeter meter = CURRENT.get();
        if (meter != null) {
            meter.addJudge(response);
        }
    }

    private synchronized void addJudge(ModelResponse response) {
        if (closed) {
            return;
        }
        judgeCalls++;
        if (response.costUsd().isPresent()) {
            judgeCostUsd += response.costUsd().getAsDouble();
        } else {
            judgeCostKnown = false;
        }
    }

    /** Records a {@link Judge}'s two scores for the same answer. */
    synchronized void recordAgreement(int first, int second) {
        scoredTwice++;
        sameScoreTwice += first == second ? 1 : 0;
    }

    synchronized RunUsage usage() {
        return new RunUsage(calls, cachedCalls, nanos, calls > 0 && timeKnown, inputTokens, outputTokens, costUsd,
                newCostUsd, calls > 0 && tokensKnown, calls > 0 && costKnown,
                judgeCalls, judgeCostUsd, judgeCalls == 0 || judgeCostKnown, scoredTwice, sameScoreTwice,
                session, mixedSessions, earliestReplayedMillis, unsavedCalls, unsavedReason);
    }

    /**
     * One run's calls: how many and how many came from a cache, how long they took (when every call
     * was timed), their tokens and cost when known, and what the new ones cost now. Then the judge's calls, and what the cache
     * did: the session the answers were asked in (null without a call), whether they came from
     * several, when the oldest one replayed from an earlier session was asked, and how many new
     * answers weren't saved, with the first reason.
     */
    record RunUsage(int calls, int cachedCalls, long nanos, boolean timeKnown, long inputTokens, long outputTokens,
            double costUsd, double newCostUsd, boolean tokensKnown, boolean costKnown,
            int judgeCalls, double judgeCostUsd, boolean judgeCostKnown, int scoredTwice, int sameScoreTwice,
            String session, boolean mixedSessions, long earliestReplayedMillis, int unsavedCalls, String unsavedReason) {

        static final RunUsage NONE = new RunUsage(0, 0, 0, false, 0, 0, 0, 0, false, false, 0, 0, true, 0, 0,
                null, false, Long.MAX_VALUE, 0, null);

        boolean timed() {
            return timeKnown;
        }

        /**
         * The run made a call whose figures verdict4j couldn't see, as an adapter reports one: its
         * latency, tokens and cost are unknown, not absent.
         */
        boolean unseenCall() {
            return calls > 0 && !timeKnown;
        }

        /** Every call of the run came from a cache. */
        boolean fromCache() {
            return calls > 0 && cachedCalls == calls;
        }
    }
}
