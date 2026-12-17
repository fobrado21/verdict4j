package io.github.fobrado21.verdict4j;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Keeps the model's answers, so a second metric over the same versions doesn't pay for them again,
 * and with {@link #onDisk} neither does the next run. Give one to {@link Experiment#withCache}; the
 * JUnit extension keeps one per test run.
 *
 * <p>An answer is kept for one slot: one side, one case, one run, and one call within that run,
 * for one model and one request. So the two sides never share an answer, even when they're the
 * same version, and every repeated run keeps its own. Only calls through {@link PromptUnderTest#run}
 * are kept. In memory the model is told apart by {@code equals}, which for most models means the
 * same object: keep it in a field, and a new instance is simply asked again. On disk it's told apart
 * by its {@link Model#named name}.
 *
 * <p>The answer is kept as the model gave it, before any {@link Model#withPrice price}, so a new price
 * needs no new call. A cached answer reports the time, tokens and cost it was recorded with, since
 * they describe the version, but the summary's "spent" counts only new calls. A call that fails
 * keeps nothing; an empty answer or a refusal is an answer and is kept.
 *
 * <p>Thread-safe: two comparisons asking for the same answer at once make one call.
 */
public final class ResponseCache {

    /** Where the time an answer was recorded comes from; tests swap it for a fixed one. */
    static volatile LongSupplier wallClock = System::currentTimeMillis;

    /**
     * This JVM's session. Answers of one session were timed under the same conditions; latency is
     * compared only within one, since last week's server load says nothing about today's.
     */
    static volatile String session = UUID.randomUUID().toString();

    private final ConcurrentHashMap<Key, CompletableFuture<Recorded>> answers = new ConcurrentHashMap<>();
    private final CacheFiles files;

    private ResponseCache(CacheFiles files) {
        this.files = files;
    }

    /** An empty cache, kept in memory: it lasts as long as the object. */
    public static ResponseCache inMemory() {
        return new ResponseCache(null);
    }

    /**
     * A cache that also keeps answers as files in {@code directory}, so a later run, or one after a
     * failed call stopped this one, pays only for the answers that aren't there yet.
     *
     * <p>Only answers of {@link Model#named named} models are kept on disk, under that name: the
     * summary says how many weren't. The name is all the cache knows of a model, so a new setting
     * under an old name replays the old answers. Nothing expires: the summary gives the date of the
     * oldest answer it replayed, and deleting files makes their answers new calls again. Each file
     * holds one answer, with its prompt and input, in plain text; a new directory gets a
     * {@code .gitignore}, so git leaves it out unless that file is deleted.
     *
     * <p>Answers are kept apart by side, like in memory, and their files start with it:
     * {@code baseline-…json}. A kept baseline is one draw of the model's noise, and every candidate
     * compared with it shares that draw; delete those files now and then to draw it again.
     *
     * @throws java.io.UncheckedIOException if the directory can't be created, before any model is called
     */
    public static ResponseCache onDisk(Path directory) {
        return new ResponseCache(new CacheFiles(Objects.requireNonNull(directory, "directory")));
    }

    /**
     * One call's place in a comparison.
     *
     * @param model the model's name in a cache on disk, else the model itself
     */
    record Key(Object model, String side, String caseKey, int run, String systemPrompt, String userMessage,
            int occurrence) {}

    /**
     * What the model answered, before any price, how long it took, and when and in which session it
     * was asked.
     */
    record Recorded(ModelResponse response, long nanos, long recordedAtMillis, String session) {

        /** An answer just received. */
        static Recorded now(ModelResponse response, long nanos) {
            return new Recorded(response, nanos, wallClock.getAsLong(), ResponseCache.session);
        }
    }

    /**
     * @param notSaved why a new answer wasn't kept on disk, or null
     */
    record Answer(Recorded recorded, boolean fromCache, String notSaved) {}

    /** What a slot keys the model on: its name when it can be kept on disk, else the model itself. */
    Object identity(Model model) {
        String name = files == null ? null : NamedModel.nameOf(model);
        return name != null ? name : PricedModel.unpriced(model);
    }

    /** The kept answer for {@code key}, or a new one from {@code call}, which is then kept. */
    Answer answer(Key key, Supplier<Recorded> call) {
        while (true) {
            CompletableFuture<Recorded> mine = new CompletableFuture<>();
            CompletableFuture<Recorded> existing = answers.putIfAbsent(key, mine);
            if (existing == null) {
                try {
                    Answer answer = load(key, call);
                    mine.complete(answer.recorded());
                    return answer;
                } catch (RuntimeException | Error e) {
                    answers.remove(key, mine);
                    mine.completeExceptionally(e);
                    throw e;
                }
            }
            try {
                return new Answer(existing.get(), true, null);
            } catch (ExecutionException e) {
                // The call this waited for failed and kept nothing: ask again, as a run of its own would.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RunFailedException("interrupted while waiting for another run's call", e);
            }
        }
    }

    // From disk if it's there, else a new call, saved on the way. Saving can fail without stopping
    // anything: the answer is paid for and correct, and the summary says it wasn't saved.
    private Answer load(Key key, Supplier<Recorded> call) {
        if (files == null) {
            return new Answer(call.get(), false, null);
        }
        if (!(key.model() instanceof String)) {
            return new Answer(call.get(), false,
                    key.model() + " has no name, so the cache can't know it again: give it one with Model.named");
        }
        Optional<Recorded> kept = files.read(key);
        if (kept.isPresent()) {
            return new Answer(kept.get(), true, null);
        }
        Recorded recorded = call.get();
        String notSaved = null;
        try {
            files.write(key, recorded);
        } catch (IOException | RuntimeException e) {
            notSaved = e.toString();
        }
        return new Answer(recorded, false, notSaved);
    }

    @Override
    public String toString() {
        return "ResponseCache[" + answers.size() + " answers" + (files == null ? "" : ", kept in " + files) + "]";
    }
}
