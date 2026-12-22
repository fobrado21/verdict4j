package io.github.fobrado21.verdict4j;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * A git ref to compare with, such as a pull request's base branch. It builds a version twice: as it
 * is in the working tree, the candidate, and with its prompt files as they were at the ref, the
 * baseline. The same check then scores both in one paired run, and a version whose files didn't
 * change needs no comparison at all.
 *
 * <pre>{@code
 * GitBaseline.Versions<PromptUnderTest> versions = GitBaseline.of("origin/main")
 *         .versions(() -> PromptUnderTest.fromResource("prompts/support.txt", MODEL));
 * if (!versions.changed().isEmpty()) {
 *     result = experiment.compare(versions.baseline(), versions.candidate(), body);
 * }
 * }</pre>
 *
 * <p>The files come from where the working tree's branch and the ref meet, their merge base, so a
 * branch that's behind the ref isn't charged with changes made on the ref since. When the branch
 * contains the ref, as the merge commit CI checks out for a pull request does, that's the ref's tip.
 * A clone too shallow to find the merge base uses the tip, and {@link #toString} says so.
 *
 * <p>Only files read through {@link PromptFile#read} or {@link PromptUnderTest#fromResource} while
 * the version is built come from the ref: a prompt read earlier and kept in a field isn't, nor one
 * read when the version is called, and the code, and anything read another way, is the working
 * tree's. So a version that is a framework's own object, a Spring AI {@code ChatClient} say, is
 * built with the text {@code PromptFile.read} gives, not with the file the framework would read.
 *
 * <p>A resource is traced back to its file in the resource directories, {@code src/test/resources}
 * then {@code src/main/resources} by default, and read at the ref as git would check it out, line
 * endings included.
 */
public final class GitBaseline {

    static final List<Path> DEFAULT_RESOURCE_DIRS =
            List.of(Path.of("src", "test", "resources"), Path.of("src", "main", "resources"));

    private final String ref;
    private final String tip;
    private final String commit;
    private final Path directory;
    private final List<Path> resourceDirs;

    private GitBaseline(String ref, String tip, String commit, Path directory, List<Path> resourceDirs) {
        this.ref = ref;
        this.tip = tip;
        this.commit = commit;
        this.directory = directory;
        this.resourceDirs = resourceDirs;
    }

    /**
     * The ref in the git working tree of the current directory.
     *
     * @throws IllegalArgumentException if the ref isn't in the clone, with how to fetch it
     */
    public static GitBaseline of(String ref) {
        return of(ref, Path.of(""));
    }

    /**
     * The ref in the git working tree of {@code directory}, whose resource directories are
     * relative to it.
     *
     * @throws IllegalArgumentException if the ref isn't in the clone, with how to fetch it
     */
    public static GitBaseline of(String ref, Path directory) {
        Objects.requireNonNull(ref, "ref");
        if (ref.isBlank() || ref.startsWith("-")) {
            throw new IllegalArgumentException("not a git ref: \"" + ref + "\"");
        }
        Path dir = Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize();
        Git.Result tip = Git.run(dir, "rev-parse", "--verify", "--quiet", ref + "^{commit}");
        if (!tip.ok()) {
            throw new IllegalArgumentException(missing(ref, dir));
        }
        // Without enough history, as in a depth-1 clone, there's no merge base: the tip it is.
        Git.Result mergeBase = Git.run(dir, "merge-base", "HEAD", tip.text());
        String commit = mergeBase.ok() ? mergeBase.text() : null;
        return new GitBaseline(ref, tip.text(), commit, dir, DEFAULT_RESOURCE_DIRS);
    }

    // Model calls cost money, so this fails before any is made, with the fix in the message.
    private static String missing(String ref, Path dir) {
        Git.Result inside = Git.run(dir, "rev-parse", "--is-inside-work-tree");
        if (!inside.ok()) {
            // Any other refusal, such as git's "dubious ownership" in a container, is git's to explain.
            return inside.err().contains("not a git repository")
                    ? dir + " isn't in a git working tree, so there's no " + ref + " to compare with"
                    : "git couldn't read the working tree at " + dir + ": " + inside.err();
        }
        // The explicit refspec matters: in a single-branch clone, as a shallow one is, plain
        // "git fetch origin main" sets only FETCH_HEAD, and origin/main still isn't there.
        String fetch = "git fetch --depth 1 origin main:refs/remotes/origin/main";
        if ("true".equals(Git.run(dir, "rev-parse", "--is-shallow-repository").text())) {
            // Fetched by name, a branch is at its latest commit, which may have moved on since a pull
            // request's merge commit was made; the action takes the merge commit's first parent.
            return ref + " isn't in this clone, which is shallow, as CI checkouts are by default. On a pull "
                    + "request, run verdict4j's baseline action (fobrado21/verdict4j/actions/baseline) first, or with "
                    + "actions/checkout set fetch-depth: 0, or fetch the branch, such as " + fetch;
        }
        return ref + " isn't in this clone. Check the name, or fetch it first, such as " + fetch;
    }

    /** This ref with its resources in {@code dirs}, relative to the working tree's directory, searched in order. */
    public GitBaseline withResourceDirs(List<Path> dirs) {
        List<Path> copy = List.copyOf(Objects.requireNonNull(dirs, "dirs"));
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("name at least one resource directory");
        }
        return new GitBaseline(ref, tip, commit, directory, copy);
    }

    /** The ref as given, such as {@code origin/main}. */
    public String ref() {
        return ref;
    }

    /**
     * The commit the baseline's files come from: the merge base of the working tree's branch and
     * the ref, or the ref's tip when this clone's history is too short to find one.
     */
    public String commit() {
        return commit != null ? commit : tip;
    }

    /**
     * Builds {@code version} from the working tree, then again with the files it reads taken from
     * the ref. Call it on the thread that reads them, and read them inside {@code version}.
     *
     * @throws IllegalStateException if a file was read for only one of the two versions, as a
     *     prompt kept in a static field is: both would have its text, and the comparison would be
     *     of one version with itself
     */
    public <V> Versions<V> versions(Supplier<? extends V> version) {
        Objects.requireNonNull(version, "version");
        VersionFiles now = new VersionFiles(this, false);
        V candidate = now.build(version);
        VersionFiles then = new VersionFiles(this, true);
        V baseline = then.build(version);

        if (!now.texts.keySet().equals(then.texts.keySet())) {
            Set<String> once = new LinkedHashSet<>(now.texts.keySet());
            once.addAll(then.texts.keySet());
            once.removeIf(resource -> now.texts.containsKey(resource) && then.texts.containsKey(resource));
            throw new IllegalStateException(String.join(", ", once) + (once.size() == 1 ? " was" : " were")
                    + " read for only one of the two versions, so both would have the same text. A prompt read once "
                    + "and kept, in a static field say, isn't read again for the baseline: read it inside the version method");
        }
        Set<String> read = new LinkedHashSet<>(now.texts.keySet());
        List<String> changed = new ArrayList<>();
        List<String> added = new ArrayList<>();
        for (String resource : read) {
            if (then.texts.get(resource) == null) {
                added.add(resource);
            } else if (changedSince(resource)) {
                changed.add(resource);
            }
        }
        return new Versions<>(this, baseline, candidate, List.copyOf(read), List.copyOf(changed), List.copyOf(added));
    }

    /** The resource's file, relative to the working tree's directory. */
    private Path sourceOf(String resource) {
        for (Path dir : resourceDirs) {
            Path file = dir.resolve(resource);
            if (Files.isRegularFile(directory.resolve(file))) {
                return file;
            }
        }
        throw new IllegalArgumentException(resource + " isn't in " + resourceDirs.stream().map(Path::toString)
                .collect(Collectors.joining(" or ")) + " under " + directory + ", so its version at " + ref
                + " can't be found. If your resources are elsewhere, name their directories (withResourceDirs, or "
                + "verdict4j.resource.dirs in JUnit)");
    }

    String checkTraceable(String resource, String text) {
        sourceOf(resource);
        return text;
    }

    // Git's own answer, as git status gives it: a file saved with other line endings than git
    // checked out is no change, where comparing the texts would call it one and pay for a run.
    private boolean changedSince(String resource) {
        String file = sourceOf(resource).toString().replace('\\', '/');
        Git.Result diff = Git.run(directory, "diff", "--quiet", "--no-ext-diff", "--no-textconv", commit(), "--", "./" + file);
        if (diff.exit() > 1) {
            throw new IllegalStateException("git couldn't compare " + file + " with " + ref + ": " + diff.err());
        }
        return diff.exit() == 1;
    }

    /** The resource's text at the ref as git would check it out, or null if its file isn't there. */
    String textAt(String resource) {
        String file = sourceOf(resource).toString().replace('\\', '/');
        String spec = commit() + ":./" + file;
        if (!Git.run(directory, "cat-file", "-e", spec).ok()) {
            return null;
        }
        // --filters applies the working tree's line endings and filters, so an unchanged file on
        // Windows reads the same as its checked-out copy; plain git show would give LF.
        Git.Result text = Git.run(directory, "cat-file", "--filters", spec);
        if (!text.ok()) {
            throw new IllegalStateException("git couldn't read " + file + " at " + ref + ": " + text.err());
        }
        return PromptFile.decode(text.out(), file + " at " + ref);
    }

    /** "origin/main at 6f763d6", saying when that's the merge base rather than the tip, or the tip for lack of one. */
    @Override
    public String toString() {
        if (commit == null) {
            return ref + " at " + shortName(tip) + " (its tip: this clone has no merge base for it)";
        }
        return ref + " at " + shortName(commit) + (commit.equals(tip) ? "" : " (the merge base; the tip is " + shortName(tip) + ")");
    }

    private static String shortName(String commit) {
        return commit.substring(0, Math.min(7, commit.length()));
    }

    /**
     * A version built from the working tree and at the ref, with the files it read and which of
     * them changed.
     */
    public static final class Versions<V> {

        private final GitBaseline from;
        private final V baseline;
        private final V candidate;
        private final List<String> read;
        private final List<String> changed;
        private final List<String> added;

        private Versions(GitBaseline from, V baseline, V candidate, List<String> read, List<String> changed,
                List<String> added) {
            this.from = from;
            this.baseline = baseline;
            this.candidate = candidate;
            this.read = read;
            this.changed = changed;
            this.added = added;
        }

        /** The version as the working tree has it. */
        public V candidate() {
            return candidate;
        }

        /**
         * The version with its files as they were at the ref.
         *
         * @throws IllegalStateException if a file it reads isn't at the ref: see {@link #added}
         */
        public V baseline() {
            if (!added.isEmpty()) {
                throw new IllegalStateException(String.join(", ", added) + (added.size() == 1 ? " is" : " are")
                        + " new since " + from.ref + ", so there's no baseline to compare with");
            }
            return baseline;
        }

        /** The resources the version read while it was built, in order. */
        public List<String> read() {
            return read;
        }

        /** The resources that differ between the working tree and the ref. Empty: nothing to compare. */
        public List<String> changed() {
            return changed;
        }

        /** The resources whose files aren't at the ref. */
        public List<String> added() {
            return added;
        }

        /** Where the baseline came from. */
        public GitBaseline from() {
            return from;
        }

        @Override
        public String toString() {
            return "Versions[" + from + ", changed " + changed + (added.isEmpty() ? "" : ", added " + added) + "]";
        }
    }
}
