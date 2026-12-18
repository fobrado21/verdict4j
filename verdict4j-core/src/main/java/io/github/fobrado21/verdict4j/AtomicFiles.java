package io.github.fobrado21.verdict4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Files written whole or not at all, for directories that several JVMs write at once. */
final class AtomicFiles {

    private static final int MOVE_ATTEMPTS = 6;

    private AtomicFiles() {}

    /**
     * Writes {@code text} to a temporary file beside {@code target}, then moves it into place, so a
     * reader in another JVM sees either the whole file or none. The directory must exist.
     */
    static void write(Path target, String text) throws IOException {
        Path temp = Files.createTempFile(target.toAbsolutePath().getParent(), target.getFileName() + ".", ".tmp");
        try {
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            for (int attempt = 1; ; attempt++) {
                try {
                    try {
                        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    break;
                } catch (AccessDeniedException e) {
                    // Windows won't replace a file that another process is moving into place or has
                    // open without sharing at that moment. Seen with two writers on one directory.
                    if (attempt == MOVE_ATTEMPTS) {
                        throw e;
                    }
                    try {
                        Thread.sleep(attempt * 5L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException e) {
                // A stray temporary file is harmless: readers only look at whole names.
            }
        }
    }
}
