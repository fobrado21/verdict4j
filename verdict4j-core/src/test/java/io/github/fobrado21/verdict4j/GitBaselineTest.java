package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Building a version at a git ref, on real repositories made in a temporary directory. The test
 * classpath is played by a class loader over the resource directory, as Maven's copy would be.
 */
class GitBaselineTest {

    private static final String PROMPT = "prompts/support.txt";
    private static final Model MODEL = request -> ModelResponse.of(request.systemPrompt());

    @TempDir
    Path repo;

    private Path init() throws IOException {
        git(repo, "init", "-q");
        // Explicit, so a system-wide setting (Git for Windows turns it on) can't change the files.
        git(repo, "config", "core.autocrlf", "false");
        return repo;
    }

    private Path write(Path dir, String resource, String text) throws IOException {
        Path file = dir.resolve("src/test/resources").resolve(resource);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    private void commit(String message) throws IOException {
        git(repo, "add", "-A");
        git(repo, "commit", "-q", "-m", message);
    }

    private static GitBaseline.Versions<PromptUnderTest> versions(GitBaseline baseline, Path module) throws Exception {
        return onClasspath(module.resolve("src/test/resources"),
                () -> baseline.versions(() -> PromptUnderTest.fromResource(PROMPT, MODEL)));
    }

    @Test
    void aChangedPromptIsBuiltAsItWasAtTheRef() throws Exception {
        write(init(), PROMPT, "Answer briefly.\n");
        commit("v1");
        write(repo, PROMPT, "Answer briefly, and repeat the order number.\n");

        GitBaseline.Versions<PromptUnderTest> versions = versions(GitBaseline.of("HEAD", repo), repo);

        assertEquals("Answer briefly.\n", versions.baseline().systemPrompt());
        assertEquals("Answer briefly, and repeat the order number.\n", versions.candidate().systemPrompt());
        assertEquals(List.of(PROMPT), versions.read());
        assertEquals(List.of(PROMPT), versions.changed());
        assertEquals(List.of(), versions.added());
    }

    @Test
    void anUnchangedPromptNeedsNoComparison() throws Exception {
        write(init(), PROMPT, "Answer briefly.\n");
        commit("v1");

        GitBaseline.Versions<PromptUnderTest> versions = versions(GitBaseline.of("HEAD", repo), repo);

        assertEquals(List.of(PROMPT), versions.read());
        assertEquals(List.of(), versions.changed());
        assertEquals(versions.candidate().systemPrompt(), versions.baseline().systemPrompt());
    }

    // The CI case: the working tree is the pull request, the ref its base branch.
    @Test
    void comparesWithAnotherBranch() throws Exception {
        write(init(), PROMPT, "Answer briefly.\n");
        commit("v1");
        git(repo, "branch", "base");
        write(repo, PROMPT, "Answer in one sentence.\n");
        commit("v2");

        GitBaseline baseline = GitBaseline.of("base", repo);
        GitBaseline.Versions<PromptUnderTest> versions = versions(baseline, repo);

        assertEquals("Answer briefly.\n", versions.baseline().systemPrompt());
        assertEquals(List.of(PROMPT), versions.changed());
        assertTrue(baseline.commit().matches("[0-9a-f]{40}"), baseline.commit());
        assertEquals("base at " + baseline.commit().substring(0, 7), baseline.toString());
    }

    // Git for Windows checks text out with CRLF. The baseline must read as checked out, and a file
    // saved back with LF is no change, as git status says.
    @Test
    void lineEndingsAreAsGitWouldCheckThemOut() throws Exception {
        init();
        git(repo, "config", "core.autocrlf", "true");
        Path file = write(repo, PROMPT, "line one\nline two\n");
        commit("v1");
        Files.delete(file);
        git(repo, "checkout", "--", ".");
        assertEquals("line one\r\nline two\r\n", Files.readString(file), "checked out with CRLF");

        GitBaseline.Versions<PromptUnderTest> asCheckedOut = versions(GitBaseline.of("HEAD", repo), repo);
        Files.writeString(file, "line one\nline two\n");
        GitBaseline.Versions<PromptUnderTest> savedWithLf = versions(GitBaseline.of("HEAD", repo), repo);

        assertEquals("line one\r\nline two\r\n", asCheckedOut.baseline().systemPrompt());
        assertEquals(List.of(), asCheckedOut.changed());
        assertEquals(List.of(), savedWithLf.changed());
    }

    @Test
    void aPromptNewSinceTheRefHasNoBaseline() throws Exception {
        write(init(), "prompts/other.txt", "Other.\n");
        commit("v1");
        write(repo, PROMPT, "New.\n");

        GitBaseline.Versions<PromptUnderTest> versions = versions(GitBaseline.of("HEAD", repo), repo);

        assertEquals(List.of(PROMPT), versions.added());
        assertEquals(List.of(), versions.changed());
        assertEquals("New.\n", versions.candidate().systemPrompt());
        IllegalStateException e = assertThrows(IllegalStateException.class, versions::baseline);
        assertEquals(PROMPT + " is new since HEAD, so there's no baseline to compare with", e.getMessage());
    }

    // A module in a subdirectory of the repository, as in a multi-module build.
    @Test
    void findsTheFilesOfAModuleInASubdirectory() throws Exception {
        init();
        Path module = Files.createDirectories(repo.resolve("support-module"));
        write(module, PROMPT, "v1\n");
        commit("v1");
        write(module, PROMPT, "v2\n");

        GitBaseline.Versions<PromptUnderTest> versions = versions(GitBaseline.of("HEAD", module), module);

        assertEquals("v1\n", versions.baseline().systemPrompt());
        assertEquals(List.of(PROMPT), versions.changed());
    }

    @Test
    void resourcesElsewhereNeedTheirDirectoryNamed() throws Exception {
        init();
        Path file = repo.resolve("prompts-dir").resolve(PROMPT);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "v1\n");
        commit("v1");
        Files.writeString(file, "v2\n");
        GitBaseline baseline = GitBaseline.of("HEAD", repo);
        Callable<GitBaseline.Versions<PromptUnderTest>> build =
                () -> baseline.versions(() -> PromptUnderTest.fromResource(PROMPT, MODEL));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> onClasspath(repo.resolve("prompts-dir"), build));
        GitBaseline.Versions<PromptUnderTest> named = onClasspath(repo.resolve("prompts-dir"),
                () -> baseline.withResourceDirs(List.of(Path.of("prompts-dir")))
                        .versions(() -> PromptUnderTest.fromResource(PROMPT, MODEL)));

        assertTrue(e.getMessage().startsWith(PROMPT + " isn't in src" + java.io.File.separator + "test"), e.getMessage());
        assertTrue(e.getMessage().endsWith("If your resources are elsewhere, name their directories (withResourceDirs, or "
                + "verdict4j.resource.dirs in JUnit)"), e.getMessage());
        assertEquals("v1\n", named.baseline().systemPrompt());
    }

    // Model calls cost money: a ref that isn't there fails before any, with the fix.
    @Test
    void aRefThatIsntThereFailsWithTheFix() throws Exception {
        write(init(), PROMPT, "v1\n");
        commit("v1");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GitBaseline.of("origin/main", repo));

        assertEquals("origin/main isn't in this clone. Check the name, or fetch it first, such as "
                + "git fetch --depth 1 origin main:refs/remotes/origin/main", e.getMessage());
    }

    // A branch behind the ref must not be charged with what changed on the ref since it left: that
    // would compare someone else's edit, reversed, and pay for it.
    @Test
    void aBranchBehindTheRefIsComparedWhereItLeftIt() throws Exception {
        write(init(), "prompts/x.txt", "x1\n");
        write(repo, "prompts/y.txt", "y1\n");
        commit("fork");
        String fork = gitOutput(repo, "rev-parse", "HEAD");
        git(repo, "checkout", "-q", "-b", "feature");
        write(repo, "prompts/y.txt", "y2\n");
        commit("the branch edits y");
        git(repo, "checkout", "-q", "main");
        write(repo, "prompts/x.txt", "x2\n");
        commit("main edits x since");
        String tip = gitOutput(repo, "rev-parse", "HEAD");
        git(repo, "checkout", "-q", "feature");

        GitBaseline baseline = GitBaseline.of("main", repo);
        GitBaseline.Versions<PromptUnderTest> x = onClasspath(repo.resolve("src/test/resources"),
                () -> baseline.versions(() -> PromptUnderTest.fromResource("prompts/x.txt", MODEL)));
        GitBaseline.Versions<PromptUnderTest> y = onClasspath(repo.resolve("src/test/resources"),
                () -> baseline.versions(() -> PromptUnderTest.fromResource("prompts/y.txt", MODEL)));

        assertEquals(fork, baseline.commit());
        assertEquals("main at " + fork.substring(0, 7) + " (the merge base; the tip is " + tip.substring(0, 7) + ")",
                baseline.toString());
        assertEquals(List.of(), x.changed(), "x changed on main, not on this branch");
        assertEquals(List.of("prompts/y.txt"), y.changed());
        assertEquals("y1\n", y.baseline().systemPrompt());
    }

    // A depth-1 clone can't find the merge base. The tip is then the baseline, which is right for
    // the merge commit CI checks out for a pull request, and the name says so.
    @Test
    void aCloneTooShallowForAMergeBaseUsesTheTipAndSaysSo(@TempDir Path clones) throws Exception {
        write(init(), PROMPT, "v1\n");
        commit("v1");
        git(repo, "checkout", "-q", "-b", "feature");
        write(repo, PROMPT, "v2\n");
        commit("v2");
        String tip = gitOutput(repo, "rev-parse", "main");
        git(clones, "clone", "-q", "--depth", "1", "--branch", "feature", repo.toUri().toString(), "shallow");
        Path shallow = clones.resolve("shallow");
        git(shallow, "fetch", "-q", "--depth", "1", "origin", "main:refs/remotes/origin/main");

        GitBaseline baseline = GitBaseline.of("origin/main", shallow);

        assertEquals(tip, baseline.commit());
        assertEquals("origin/main at " + tip.substring(0, 7) + " (its tip: this clone has no merge base for it)",
                baseline.toString());
    }

    // A prompt read once and kept would be the same text in both versions: an A/A run reported as
    // a comparison with the ref.
    @Test
    void aPromptKeptAfterItsFirstReadIsRefused() throws Exception {
        write(init(), PROMPT, "v1\n");
        commit("v1");
        write(repo, PROMPT, "v2\n");
        GitBaseline baseline = GitBaseline.of("HEAD", repo);
        AtomicReference<PromptUnderTest> kept = new AtomicReference<>();

        IllegalStateException e = onClasspath(repo.resolve("src/test/resources"), () -> assertThrows(IllegalStateException.class,
                () -> baseline.versions(() -> kept.updateAndGet(
                        prompt -> prompt != null ? prompt : PromptUnderTest.fromResource(PROMPT, MODEL)))));

        assertEquals(PROMPT + " was read for only one of the two versions, so both would have the same text. A prompt "
                + "read once and kept, in a static field say, isn't read again for the baseline: read it inside the "
                + "version method", e.getMessage());
    }

    // What CI checkouts are by default: one commit, and no base branch.
    @Test
    void aShallowCloneSaysHowToFetchMore(@TempDir Path clones) throws Exception {
        write(init(), PROMPT, "v1\n");
        commit("v1");
        write(repo, PROMPT, "v2\n");
        commit("v2");
        git(clones, "clone", "-q", "--depth", "1", repo.toUri().toString(), "shallow");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GitBaseline.of("HEAD~1", clones.resolve("shallow")));

        assertTrue(e.getMessage().startsWith("HEAD~1 isn't in this clone, which is shallow"), e.getMessage());
        assertTrue(e.getMessage().contains("run verdict4j's baseline action (fobrado21/verdict4j/actions/baseline) first, "
                + "or with actions/checkout set fetch-depth: 0"), e.getMessage());
    }

    @Test
    void outsideAGitWorkingTreeSaysSo(@TempDir Path plain) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GitBaseline.of("HEAD", plain));

        assertTrue(e.getMessage().endsWith(" isn't in a git working tree, so there's no HEAD to compare with"), e.getMessage());
    }

    @Test
    void refusesWhatIsntARef() throws Exception {
        init();

        assertThrows(IllegalArgumentException.class, () -> GitBaseline.of("--output=x", repo));
        assertThrows(IllegalArgumentException.class, () -> GitBaseline.of(" ", repo));
        assertThrows(NullPointerException.class, () -> GitBaseline.of(null, repo));
        assertThrows(IllegalArgumentException.class, () -> GitBaseline.of("HEAD", repo).withResourceDirs(List.of()));
    }

    // A version built without reading a file has nothing that could come from the ref.
    @Test
    void aVersionThatReadsNoFilesReadsNothing() throws Exception {
        write(init(), PROMPT, "v1\n");
        commit("v1");

        GitBaseline.Versions<PromptUnderTest> versions = GitBaseline.of("HEAD", repo)
                .versions(() -> PromptUnderTest.of("Inline prompt.", MODEL));

        assertEquals(List.of(), versions.read());
        assertEquals(List.of(), versions.changed());
    }

    // Only reads while a version is built are redirected, and a build that fails leaves nothing
    // behind on the thread.
    @Test
    void readsOutsideABuildComeFromTheClasspath() throws Exception {
        write(init(), PROMPT, "v1\n");
        commit("v1");
        write(repo, PROMPT, "v2\n");
        GitBaseline baseline = GitBaseline.of("HEAD", repo);

        String after = onClasspath(repo.resolve("src/test/resources"), () -> {
            assertThrows(IllegalStateException.class, () -> baseline.versions(() -> {
                PromptUnderTest.fromResource(PROMPT, MODEL);
                throw new IllegalStateException("the version failed");
            }));
            return PromptUnderTest.fromResource(PROMPT, MODEL).systemPrompt();
        });

        assertEquals("v2\n", after);
    }

    // The point of it: one paired run, the same check on both sides, the old prompt against the new.
    @Test
    void theTwoVersionsGoStraightIntoAComparison() throws Exception {
        write(init(), PROMPT, "Answer.\n");
        commit("v1");
        write(repo, PROMPT, "Answer, and repeat the order number.\n");
        Model model = request -> ModelResponse.of(request.systemPrompt().contains("repeat")
                ? "Order " + request.userMessage() + " ships today." : "It ships today.");
        List<Case> cases = IntStream.range(0, 20).mapToObj(i -> Case.of("c-" + i, String.valueOf(4100 + i), Map.of())).toList();

        GitBaseline.Versions<PromptUnderTest> versions = onClasspath(repo.resolve("src/test/resources"),
                () -> GitBaseline.of("HEAD", repo).versions(() -> PromptUnderTest.fromResource(PROMPT, model)));
        ExperimentResult result = Experiment.of(cases).compare(versions.baseline(), versions.candidate(),
                (c, version) -> Checks.check(version.run(c.input())).contains(c.input()));

        assertSame(Verdict.BETTER, result.comparison().verdict());
        assertEquals(0.0, result.comparison().baselineMean());
        assertEquals(1.0, result.comparison().candidateMean());
    }

    /** Stands in for a framework's own object, such as a Spring AI ChatClient or a LangChain4j AI service. */
    private record Chatbot(String system) {}

    // The app keeps its prompt in src/main/resources, where the framework reads it. The test reads
    // it through PromptFile while the version is built, and gives the text to the framework's builder.
    @Test
    void aFrameworksOwnObjectIsBuiltWithItsPromptAtTheRef() throws Exception {
        Path prompt = init().resolve("src/main/resources/prompts/system.st");
        Files.createDirectories(prompt.getParent());
        Files.writeString(prompt, "Look owners up yourself.\nAnswer briefly.\n");
        commit("v1");
        Files.writeString(prompt, "Answer briefly.\n");

        GitBaseline.Versions<Chatbot> versions = onClasspath(repo.resolve("src/main/resources"),
                () -> GitBaseline.of("HEAD", repo).versions(() -> new Chatbot(PromptFile.read("/prompts/system.st"))));

        assertEquals(new Chatbot("Look owners up yourself.\nAnswer briefly.\n"), versions.baseline());
        assertEquals(new Chatbot("Answer briefly.\n"), versions.candidate());
        assertEquals(List.of("prompts/system.st"), versions.read());
        assertEquals(List.of("prompts/system.st"), versions.changed());
    }

    // As LangChain4j's systemMessageProvider(id -> PromptFile.read(...)) would: read at every call,
    // on the run's thread, long after the version was built, so both sides get today's text. Nothing
    // is read while the version is built, which the JUnit extension refuses.
    @Test
    void aPromptReadOnlyWhenTheFrameworkCallsIsntReadWhileTheVersionIsBuilt() throws Exception {
        write(init(), PROMPT, "v1\n");
        commit("v1");
        write(repo, PROMPT, "v2\n");

        onClasspath(repo.resolve("src/test/resources"), () -> {
            GitBaseline.Versions<Function<String, String>> versions = GitBaseline.of("HEAD", repo)
                    .<Function<String, String>>versions(() -> input -> PromptFile.read(PROMPT) + input);

            assertEquals(List.of(), versions.read());
            assertEquals("v2\nhello", versions.baseline().apply("hello"));
            return null;
        });
    }

    private static <T> T onClasspath(Path root, Callable<T> body) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, null)) {
            thread.setContextClassLoader(loader);
            return body.call();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static String gitOutput(Path dir, String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(dir.toFile()).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        try {
            assertEquals(0, process.waitFor(), String.join(" ", args));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        return output;
    }

    private static void git(Path dir, String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of("git", "-c", "user.name=verdict4j", "-c", "user.email=test@example.com",
                "-c", "commit.gpgsign=false", "-c", "init.defaultBranch=main"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            assertEquals(0, process.waitFor(), String.join(" ", args) + ": " + output);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }
}
