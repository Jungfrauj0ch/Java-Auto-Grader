package ui.web;

import java.nio.charset.StandardCharsets;

/**
 * A response produced by an API handler: JSON (serialised when the reply is created, so a
 * serialisation bug becomes a clean 500) or a file download.
 */
final class Reply {

    private final int status;
    private final String contentType;
    private final byte[] body;
    private final String fileName;

    private Reply(int status, String contentType, byte[] body, String fileName) {
        this.status = status;
        this.contentType = contentType;
        this.body = body;
        this.fileName = fileName;
    }

    static Reply json(Object value) {
        return json(200, value);
    }

    static Reply json(int status, Object value) {
        return new Reply(status, HttpIO.JSON, Json.write(value).getBytes(StandardCharsets.UTF_8), null);
    }

    /**
     * A download. {@code fileName} must be a plain name built by the server (letters, digits,
     * dot, dash, underscore); it is placed in a quoted {@code Content-Disposition} header.
     */
    static Reply file(String contentType, String fileName, byte[] body) {
        if (!fileName.matches("[A-Za-z0-9._-]{1,100}")) {
            throw new IllegalArgumentException("Unsafe download name");
        }
        return new Reply(200, contentType, body, fileName);
    }

    int status() {
        return status;
    }

    String contentType() {
        return contentType;
    }

    byte[] body() {
        return body;
    }

    /** Download name, or null for JSON. */
    String fileName() {
        return fileName;
    }
}
