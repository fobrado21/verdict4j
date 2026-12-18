package io.github.fobrado21.verdict4j;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The files a version reads while a {@link GitBaseline} builds it, on that thread: as they are now
 * for the candidate, as they were at the ref for the baseline. Outside a build, reads go straight
 * to the classpath.
 */
final class VersionFiles {

    private static final ThreadLocal<VersionFiles> CURRENT = new ThreadLocal<>();

    private final GitBaseline git;
    private final boolean atRef;
    /** Each resource read, in order, with its text; null for a file that isn't at the ref. */
    final Map<String, String> texts = new LinkedHashMap<>();

    VersionFiles(GitBaseline git, boolean atRef) {
        this.git = git;
        this.atRef = atRef;
    }

    <V> V build(Supplier<? extends V> version) {
        VersionFiles previous = CURRENT.get();
        CURRENT.set(this);
        try {
            return version.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /** A resource's text: from the classpath, or at the ref while a baseline is built. */
    static String text(String resource, Supplier<String> fromClasspath) {
        VersionFiles files = CURRENT.get();
        // Read now in every case, so a missing resource fails the usual way.
        String now = fromClasspath.get();
        if (files == null) {
            return now;
        }
        String text = files.atRef ? files.git.textAt(resource) : files.git.checkTraceable(resource, now);
        files.texts.put(resource, text);
        // A file new since the ref: the build goes on with today's text, and the baseline is refused.
        return text == null ? now : text;
    }
}
