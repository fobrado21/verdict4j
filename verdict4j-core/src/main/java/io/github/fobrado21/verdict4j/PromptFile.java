package io.github.fobrado21.verdict4j;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Reads a prompt file from the classpath, so a version built in your own code, such as a Spring AI
 * {@code ChatClient} or a LangChain4j AI service, can be compared with itself as it was on a git
 * branch. While a {@link GitBaseline} builds the baseline, the file is read as it was at the ref.
 *
 * <pre>{@code
 * @Candidate
 * ChatClient current() {
 *     return chatbot(PromptFile.read("prompts/system.st"));
 * }
 * }</pre>
 *
 * <p>Read it while the version is built, inside the {@code @Candidate} method, and give the text to
 * the framework. Read later, when the version is called, it's today's text on both sides; the
 * JUnit extension refuses a candidate that read no file while it was built. It can't tell whether
 * the text is used: a version that reads the file and then calls the app's own object, built with
 * today's prompt, compares that prompt with itself.
 */
public final class PromptFile {

    private PromptFile() {}

    /**
     * The text of a UTF-8 file on the classpath, such as {@code prompts/system.st} under
     * {@code src/main/resources}; a leading {@code /} is ignored. While a {@link GitBaseline}
     * builds the baseline, the file as it was at the git ref.
     *
     * @throws IllegalArgumentException if the file isn't there or isn't valid UTF-8
     */
    public static String read(String resource) {
        Objects.requireNonNull(resource, "resource");
        String path = resource.startsWith("/") ? resource.substring(1) : resource;
        return VersionFiles.text(path, () -> fromClasspath(path));
    }

    private static String fromClasspath(String path) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = PromptFile.class.getClassLoader();
        }
        try (InputStream in = loader.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalArgumentException(
                        "prompt " + path + " isn't on the classpath; put it under src/test/resources or src/main/resources");
            }
            return decode(in.readAllBytes(), path);
        } catch (IOException e) {
            throw new UncheckedIOException("couldn't read prompt " + path, e);
        }
    }

    static String decode(byte[] bytes, String path) {
        int start = bytes.length >= 3 && bytes[0] == (byte) 0xEF && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF
                ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, start, bytes.length - start))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("prompt " + path + " isn't valid UTF-8", e);
        }
    }
}
