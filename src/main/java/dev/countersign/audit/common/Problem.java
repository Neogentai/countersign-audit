package dev.countersign.audit.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.util.List;

/** RFC 9457 Problem Details body. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Problem(URI type, String title, int status, String detail, URI instance, List<FieldError> errors) {

    public static final String MEDIA_TYPE = "application/problem+json";
    private static final URI BLANK = URI.create("about:blank");

    public record FieldError(String field, String message) {}

    public static Problem of(int status, String title, String detail, URI instance) {
        return of(status, title, detail, instance, List.of());
    }

    public static Problem of(int status, String title, String detail, URI instance, List<FieldError> errors) {
        return new Problem(BLANK, title, status, detail, instance, errors);
    }
}
