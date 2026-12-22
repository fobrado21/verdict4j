package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PromptFileTest {

    @Test
    void readsAFileFromTheClasspath() {
        assertEquals("You answer questions about orders. Be brief.\n", PromptFile.read("prompts/support.txt"));
    }

    // As Spring writes it, classpath:/prompts/system.st, and LangChain4j's fromResource = "/prompts/system.st".
    @Test
    void aLeadingSlashNamesTheSameFile() {
        assertEquals(PromptFile.read("prompts/support.txt"), PromptFile.read("/prompts/support.txt"));
    }

    @Test
    void dropsAByteOrderMark() {
        assertEquals("Héllo.\n", PromptFile.read("prompts/with-bom.txt"));
    }

    @Test
    void saysWhereItLookedForAMissingFile() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> PromptFile.read("prompts/missing.txt"));

        assertEquals("prompt prompts/missing.txt isn't on the classpath; put it under src/test/resources or src/main/resources",
                failure.getMessage());
    }

    @Test
    void refusesAFileThatIsntUtf8(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("prompts"));
        Files.write(root.resolve("prompts/latin1.txt"), new byte[] {'c', 'a', 'f', (byte) 0xE9});
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, null)) {
            thread.setContextClassLoader(loader);

            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> PromptFile.read("prompts/latin1.txt"));

            assertEquals("prompt prompts/latin1.txt isn't valid UTF-8", failure.getMessage());
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test
    void refusesNull() {
        assertThrows(NullPointerException.class, () -> PromptFile.read(null));
    }
}
