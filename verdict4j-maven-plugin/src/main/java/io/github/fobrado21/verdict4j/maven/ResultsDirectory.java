package io.github.fobrado21.verdict4j.maven;

import io.github.fobrado21.verdict4j.internal.Results;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.maven.plugin.MojoExecutionException;

/** The directory the tests write their results files to, as both goals see it. */
final class ResultsDirectory {

    /** Left by the prepare goal: the results here are from this build. */
    static final String MARKER = ".prepared";

    private static final String MARKER_TEXT = """
            Written by verdict4j-maven-plugin's prepare goal, which cleared this directory when the build
            started: every results file here is from that build.
            """;

    private ResultsDirectory() {}

    /** The setting, relative to the project's directory as the tests' working directory is. */
    static Path resolve(File basedir, String setting) throws MojoExecutionException {
        if (setting == null || setting.isBlank()) {
            throw new MojoExecutionException("verdict4j.results.dir is empty, which turns results files off: "
                    + "the plugin needs them, so leave it unset or name a directory");
        }
        Path path = Path.of(setting.trim());
        return path.isAbsolute() ? path : basedir.toPath().resolve(path);
    }

    /**
     * Removes the results files and the marker of earlier builds, then leaves a new marker. Refuses
     * a directory that holds anything else: it was set to one that isn't verdict4j's own, and
     * clearing it would delete someone's files.
     *
     * @return how many results files it removed
     */
    static int clear(Path directory) throws IOException, MojoExecutionException {
        List<Path> ours = new ArrayList<>();
        if (Files.exists(directory)) {
            List<Path> others = new ArrayList<>();
            try (Stream<Path> files = Files.list(directory)) {
                files.forEach(file -> {
                    String name = file.getFileName().toString();
                    boolean known = Files.isRegularFile(file) && (Results.written(name) || name.equals(MARKER));
                    (known ? ours : others).add(file);
                });
            }
            if (!others.isEmpty()) {
                throw new MojoExecutionException(directory + " holds files verdict4j didn't write ("
                        + others.stream().map(file -> file.getFileName().toString()).sorted().limit(5)
                                .collect(Collectors.joining(", "))
                        + "), so it isn't cleared: set verdict4j.results.dir to a directory of its own");
            }
            for (Path file : ours) {
                Files.delete(file);
            }
        }
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(MARKER), MARKER_TEXT, StandardCharsets.UTF_8);
        return (int) ours.stream().filter(file -> file.getFileName().toString().endsWith(".json")).count();
    }

    /** Whether the prepare goal cleared the directory, so its results are from one build. */
    static boolean prepared(Path directory) {
        return Files.isRegularFile(directory.resolve(MARKER));
    }
}
