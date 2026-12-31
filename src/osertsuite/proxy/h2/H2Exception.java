package osertsuite.proxy.h2;

/**
 * A breach of the HTTP/2 rules, with the error code (RFC 9113 section 7) to report it under.
 * With stream 0 it ends the connection; with a stream number it ends that stream only.
 */
final class H2Exception extends Exception {
    private static final long serialVersionUID = 1L;

    final int code;
    final int stream;

    H2Exception(int code, int stream, String message) {
        super(message);
        this.code = code;
        this.stream = stream;
    }

    static H2Exception connection(int code, String message) { return new H2Exception(code, 0, message); }
    static H2Exception stream(int code, int stream, String message) { return new H2Exception(code, stream, message); }

    boolean endsConnection() { return stream == 0; }
}
