package io.github.fobrado21.verdict4j.internal;

import java.util.Objects;

/**
 * The run of a comparison that model calls count for, so verdict4j's framework adapters can measure
 * calls that don't go through {@code PromptUnderTest}. For verdict4j's own modules: public only so
 * they can reach it, with no compatibility promise.
 *
 * <p>The work is done in the core package, which registers itself here as it loads.
 */
public final class Calls {

    private static volatile Access access;

    private Calls() {}

    /**
     * One run of a comparison. Safe to use from any thread: a framework may call back on its own.
     * Once the run has ended it ignores what it's told, so a late callback can't change a result.
     */
    public interface Run {

        /**
         * Records one model call: how long it took, and its tokens and cost when known. Null means
         * unknown, never 0: one call without a figure leaves the run's figure unknown, since a partial
         * sum would look cheap.
         */
        void record(long nanos, Long inputTokens, Long outputTokens, Double costUsd);

        /**
         * Records a call whose figures weren't seen, such as one through an entry point an adapter
         * doesn't measure, so the run's latency, tokens and cost read as not measured rather than
         * smaller than they were.
         */
        void recordUnmeasured();

        /**
         * Runs {@code task} with this as the calling thread's run, so the calls made inside it, as a
         * framework makes the next one from its callback, count for this run.
         */
        void bind(Runnable task);

        /**
         * Starts timing a call whose figures come later, from any thread, as a streamed answer's do.
         * A run that ends before the call does reads as not measured: its last call's figures never
         * came, and leaving the call out would make the run look cheaper.
         */
        Call start();
    }

    /** A call started with {@link Run#start()}. Only its first end counts. */
    public interface Call {

        /** The call is done: its time runs from its start to now. Null means unknown, never 0. */
        void end(Long inputTokens, Long outputTokens, Double costUsd);

        /** The call ended without figures, such as with an error. */
        void endUnmeasured();
    }

    /** What the core package does for this class. */
    public interface Access {

        Run current();

        void unattributed();

        long now();
    }

    /** The run going on this thread, or null outside a comparison's run. */
    public static Run current() {
        return access().current();
    }

    /**
     * Says a call was made on a thread no run is bound to. It could belong to any run going on, so
     * each of them reads as not measured rather than leave it out; outside a comparison it does
     * nothing.
     */
    public static void unattributed() {
        access().unattributed();
    }

    /** The clock calls are timed by, in nanoseconds; verdict4j's tests move it themselves. */
    public static long now() {
        return access().now();
    }

    /** Called once, by the core package. */
    public static void register(Access implementation) {
        synchronized (Calls.class) {
            if (access != null) {
                throw new IllegalStateException("already registered");
            }
            access = Objects.requireNonNull(implementation, "implementation");
        }
    }

    private static Access access() {
        Access current = access;
        if (current == null) {
            try {
                // Its static initializer registers it.
                Class.forName("io.github.fobrado21.verdict4j.RunMeter", true, Calls.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("verdict4j-core is incomplete", e);
            }
            current = access;
        }
        return current;
    }
}
