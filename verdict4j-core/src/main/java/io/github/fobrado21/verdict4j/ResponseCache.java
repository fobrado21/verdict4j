package io.github.fobrado21.verdict4j;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/**
 * Keeps the model's answers, so a second metric over the same versions doesn't pay for them again.
 * Give one to {@link Experiment#withCache}; the JUnit extension keeps one per test run.
 *
 * <p>An answer is kept for one slot: one side, one case, one run, and one call within that run,
 * for one model and one request. So the two sides never share an answer, even when they're the
 * same version, and every repeated run keeps its own. Only calls through {@link PromptUnderTest#run}
 * are kept. The model is told apart by {@code equals}, which for most models means the same object:
 * keep it in a field, and a new instance is simply asked again.
 *
 * <p>The answer is kept as the model gave it, before any {@link Model#withPrice price}, so a new price
 * needs no new call. A cached answer reports the time, tokens and cost it was recorded with, since
 * they describe the version, but the summary's "spent" counts only new calls. A call that fails
 * keeps nothing; an empty answer or a refusal is an answer and is kept.
 *
 * <p>In memory only, so it lasts as long as the object. Thread-safe: two comparisons asking for the
 * same answer at once make one call.
 */
public final class ResponseCache {

    private final ConcurrentHashMap<Key, CompletableFuture<Recorded>> answers = new ConcurrentHashMap<>();

    private ResponseCache() {}

    /** An empty cache, kept in memory. */
    public static ResponseCache inMemory() {
        return new ResponseCache();
    }

    /** One call's place in a comparison. */
    record Key(Model model, String side, String caseKey, int run, String systemPrompt, String userMessage,
            int occurrence) {}

    /** What the model answered, before any price, and how long it took. */
    record Recorded(ModelResponse response, long nanos) {}

    record Answer(Recorded recorded, boolean fromCache) {}

    /** The kept answer for {@code key}, or a new one from {@code call}, which is then kept. */
    Answer answer(Key key, Supplier<Recorded> call) {
        while (true) {
            CompletableFuture<Recorded> mine = new CompletableFuture<>();
            CompletableFuture<Recorded> existing = answers.putIfAbsent(key, mine);
            if (existing == null) {
                try {
                    Recorded recorded = call.get();
                    mine.complete(recorded);
                    return new Answer(recorded, false);
                } catch (RuntimeException | Error e) {
                    answers.remove(key, mine);
                    mine.completeExceptionally(e);
                    throw e;
                }
            }
            try {
                return new Answer(existing.get(), true);
            } catch (ExecutionException e) {
                // The call this waited for failed and kept nothing: ask again, as a run of its own would.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RunFailedException("interrupted while waiting for another run's call", e);
            }
        }
    }

    @Override
    public String toString() {
        return "ResponseCache[" + answers.size() + " answers]";
    }
}
