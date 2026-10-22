package ui.web;

/**
 * An expected API failure, answered with the error envelope from {@code app/web/API.md}:
 * {@code {"error": {"status", "code", "message"}}}. The message is shown to the user, so it must
 * never contain stack traces, file contents or other users' data.
 */
final class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String code;
    private final transient String allow;

    ApiException(int status, String code, String message) {
        this(status, code, message, null);
    }

    private ApiException(int status, String code, String message, String allow) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
        this.allow = allow;
    }

    int status() {
        return status;
    }

    String code() {
        return code;
    }

    /** Value for the {@code Allow} header of a 405, otherwise null. */
    String allow() {
        return allow;
    }

    static ApiException badRequest(String message) {
        return new ApiException(400, "bad_request", message);
    }

    static ApiException unauthenticated() {
        return new ApiException(401, "unauthenticated", "Please sign in.");
    }

    static ApiException invalidCredentials() {
        return new ApiException(401, "invalid_credentials", "Incorrect username or password.");
    }

    static ApiException forbidden(String message) {
        return new ApiException(403, "forbidden", message);
    }

    static ApiException csrf(String message) {
        return new ApiException(403, "csrf", message);
    }

    static ApiException notFound(String message) {
        return new ApiException(404, "not_found", message);
    }

    static ApiException methodNotAllowed(String allow) {
        return new ApiException(405, "method_not_allowed", "This address does not accept that method.", allow);
    }

    static ApiException conflict(String message) {
        return new ApiException(409, "conflict", message);
    }

    static ApiException tooLarge() {
        return new ApiException(413, "too_large", "The request body is larger than 16 KiB.");
    }

    static ApiException locked() {
        return new ApiException(429, "locked", "Too many failed sign-ins for that username. Try again in a few minutes.");
    }
}
