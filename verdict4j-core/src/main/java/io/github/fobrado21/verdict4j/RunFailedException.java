package io.github.fobrado21.verdict4j;

/**
 * A run couldn't finish, usually because the model call failed. The whole comparison stops:
 * scoring the run as a failure would make that side look worse than it is.
 */
public final class RunFailedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    RunFailedException(String message, Throwable cause) {
        super(message, cause);
    }
}
