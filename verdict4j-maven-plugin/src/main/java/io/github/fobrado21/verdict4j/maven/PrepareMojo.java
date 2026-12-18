package io.github.fobrado21.verdict4j.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/**
 * Clears the results files that earlier builds left, so the report goal counts this build's
 * comparisons only: not one from a test renamed since, or left out with {@code -Dtest}. Runs when
 * the build starts.
 */
@Mojo(name = "prepare", defaultPhase = LifecyclePhase.INITIALIZE, threadSafe = true)
public class PrepareMojo extends AbstractMojo {

    /** Creates the goal; Maven sets its parameters. */
    public PrepareMojo() {}

    @Parameter(defaultValue = "${project.basedir}", readonly = true, required = true)
    File basedir;

    /**
     * Where the tests write their results files, relative to the project's directory: the JUnit
     * extension's setting of the same name.
     */
    @Parameter(property = "verdict4j.results.dir", defaultValue = "${project.build.directory}/verdict4j/results")
    String resultsDirectory;

    @Override
    public void execute() throws MojoExecutionException {
        Path directory = ResultsDirectory.resolve(basedir, resultsDirectory);
        try {
            int removed = ResultsDirectory.clear(directory);
            if (removed > 0) {
                getLog().info("Removed " + removed + (removed == 1 ? " results file" : " results files")
                        + " of an earlier build from " + directory);
            }
        } catch (IOException e) {
            throw new MojoExecutionException("couldn't clear " + directory + ": " + e, e);
        }
    }
}
