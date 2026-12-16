package io.github.fobrado21.verdict4j;

import java.util.function.LongSupplier;

/**
 * What the model calls of one run added up to. {@link RepeatedRuns} opens one on the run's thread,
 * and {@link PromptUnderTest#run} records each call into it. A call on another thread, or one that
 * doesn't go through a {@link PromptUnderTest}, isn't recorded: that keeps a judge's calls off the
 * version's bill, and leaves such a run "not measured" rather than free.
 */
final class RunMeter {

    private static final ThreadLocal<RunMeter> CURRENT = new ThreadLocal<>();

    /** Where time comes from; tests swap it for a clock they move themselves. */
    static volatile LongSupplier clock = System::nanoTime;

    private int calls;
    private long nanos;
    private long inputTokens;
    private long outputTokens;
    private double costUsd;
    private boolean tokensKnown = true;
    private boolean costKnown = true;
    private RunMeter previous;

    private RunMeter() {}

    /** Opens a meter on this thread for one run; {@link #close} puts back what was there before. */
    static RunMeter open() {
        RunMeter meter = new RunMeter();
        meter.previous = CURRENT.get();
        CURRENT.set(meter);
        return meter;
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

    /** Records one call of the run on this thread, if a run is being measured here. */
    static void record(long nanos, ModelResponse response) {
        RunMeter meter = CURRENT.get();
        if (meter == null) {
            return;
        }
        meter.calls++;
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
        } else {
            meter.costKnown = false;
        }
    }

    RunUsage usage() {
        return new RunUsage(calls, nanos, inputTokens, outputTokens, costUsd,
                calls > 0 && tokensKnown, calls > 0 && costKnown);
    }

    /** One run's calls: how many, how long they took, and their tokens and cost when known. */
    record RunUsage(int calls, long nanos, long inputTokens, long outputTokens, double costUsd,
            boolean tokensKnown, boolean costKnown) {

        static final RunUsage NONE = new RunUsage(0, 0, 0, 0, 0, false, false);

        boolean timed() {
            return calls > 0;
        }
    }
}
