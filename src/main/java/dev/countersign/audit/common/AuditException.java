package dev.countersign.audit.common;

import java.util.List;

/**
 * Expected failures. Sealed, so the mapper's switch is exhaustive; stackless, because they are
 * control flow, not bugs.
 */
public abstract sealed class AuditException extends RuntimeException {

    private AuditException(String message, Throwable cause) {
        super(message, cause, false, false);
    }

    /** 400: the request is malformed. {@code errors} names each bad field. */
    public static final class InvalidRequest extends AuditException {
        private final List<Problem.FieldError> errors;

        public InvalidRequest(String message, List<Problem.FieldError> errors) {
            super(message, null);
            this.errors = List.copyOf(errors);
        }

        public List<Problem.FieldError> errors() {
            return errors;
        }
    }

    /** 409: the deduplication key already holds different event data. */
    public static final class Conflict extends AuditException {
        public Conflict(String message) {
            super(message, null);
        }
    }

    /** 503: a transient storage failure. Nothing was committed; the same request may be retried. */
    public static final class Unavailable extends AuditException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
