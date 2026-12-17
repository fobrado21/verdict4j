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
 * <p>Only files read through {@link PromptUnderTest#fromResource} while the version is built come
 * from the ref; the code, and anything read another way, is the working tree's. A resource is
 * traced back to its file in the resource directories, {@code src/test/resources} then
 * {@code src/main/resources} by default, and read at the ref as git would check it out, line
 * endings included.
 */
public final class GitBaseline {

    static final List<Path> DEFAULT_RESOURCE_DIRS =
            List.of(Path.of("src", "test", "resources"), Path.of("src", "main", "resources"));

    private final String ref;
    private final String commit;
    private final Path directory;
    private final List<Path> resourceDirs;

    private GitBaseline(String ref, String commit, Path directory, List<Path> resourceDirs) {
        this.ref = ref;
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
        Git.Result commit = Git.run(dir, "rev-parse", "--verify", "--quiet", ref + "^{commit}");
        if (!commit.ok()) {
            throw new IllegalArgumentException(missing(ref, dir));
        }
        return new GitBaseline(ref, commit.text(), dir, DEFAULT_RESOURCE_DIRS);
    }

    // Model calls cost money, so this fails before any is made, with the fix in the message.
    private static String missing(String ref, Path dir) {
        if (!Git.run(dir, "rev-parse", "--is-inside-work-tree").ok()) {
            return dir + " isn't in a git working tree, so there's no " + ref + " to compare with";
        }
        if ("true".equals(Git.run(dir, "rev-parse", "--is-shallow-repository").text())) {
            return ref + " isn't in this clone, which is shallow, as CI checkouts are by default. With "
                    + "actions/checkout set fetch-depth: 0, or fetch the branch first: git fetch origin <branch>";
        }
        return ref + " isn't in this clone. Check the name, or fetch it first: git fetch origin <branch>";
    }

    /** This ref with its resources in {@code dirs}, relative to the working tree's directory, searched in order. */
    public GitBaseline withResourceDirs(List<Path> dirs) {
        List<Path> copy = List.copyOf(Objects.requireNonNull(dirs, "dirs"));
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("name at least one resource directory");
        }
        return new GitBaseline(ref, commit, directory, copy);
    }

    /** The ref as given, such as {@code origin/main}. */
    public String ref() {
        return ref;
    }

    /** The commit the ref named when this was created. */
    public String commit() {
        return commit;
    }

    /**
     * Builds {@code version} from the working tree, then again with the files it reads taken from
     * the ref. Call it on the thread that reads them.
     */
    public <V> Versions<V> versions(Supplier<? extends V> version) {
        Objects.requireNonNull(version, "version");
        VersionFiles now = new VersionFiles(this, false);
        V candidate = now.build(version);
        VersionFiles then = new VersionFiles(this, true);
        V baseline = then.build(version);

        Set<String> read = new LinkedHashSet<>(now.texts.keySet());
        read.addAll(then.texts.keySet());
        List<String> changed = new ArrayList<>();
        List<String> added = new ArrayList<>();
        for (String resource : read) {
            if (then.texts.containsKey(resource) && then.texts.get(resource) == null) {
                added.add(resource);
            } else if (!now.texts.containsKey(resource) || !then.texts.containsKey(resource) || changedSince(resource)) {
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
        Git.Result diff = Git.run(directory, "diff", "--quiet", "--no-ext-diff", "--no-textconv", commit, "--", "./" + file);
        if (diff.exit() > 1) {
            throw new IllegalStateException("git couldn't compare " + file + " with " + ref + ": " + diff.err());
        }
        return diff.exit() == 1;
    }

    /** The resource's text at the ref as git would check it out, or null if its file isn't there. */
    String textAt(String resource) {
        String file = sourceOf(resource).toString().replace('\\', '/');
        String spec = commit + ":./" + file;
        if (!Git.run(directory, "cat-file", "-e", spec).ok()) {
            return null;
        }
        // --filters applies the working tree's line endings and filters, so an unchanged file on
        // Windows reads the same as its checked-out copy; plain git show would give LF.
        Git.Result text = Git.run(directory, "cat-file", "--filters", spec);
        if (!text.ok()) {
            throw new IllegalStateException("git couldn't read " + file + " at " + ref + ": " + text.err());
        }
        return PromptUnderTest.decode(text.out(), file + " at " + ref);
    }

    @Override
    public String toString() {
        return ref + " at " + commit.substring(0, Math.min(7, commit.length()));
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
