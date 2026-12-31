package osertsuite.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Chunked transfer coding (RFC 9112 section 7.1) of a body held whole. */
public final class Chunked {
    private Chunked() {}

    /** The data of a chunked body, or null when it is malformed; trailers after the last chunk are dropped. */
    public static byte[] decode(byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int at = 0;
        while (true) {
            int eol = -1;
            for (int i = at; i < body.length; i++) if (body[i] == '\n') { eol = i; break; }
            if (eol < 0) return null;
            String size = new String(body, at, eol - at, StandardCharsets.ISO_8859_1).strip();
            int ext = size.indexOf(';');
            if (ext >= 0) size = size.substring(0, ext).strip();
            if (size.isEmpty() || size.length() > 7) return null;
            for (int i = 0; i < size.length(); i++) if (Character.digit(size.charAt(i), 16) < 0) return null;
            int n = Integer.parseInt(size, 16);
            at = eol + 1;
            if (n == 0) return out.toByteArray();
            if (at + n > body.length) return null;
            out.write(body, at, n);
            at += n;
            if (at < body.length && body[at] == '\r') at++;
            if (at >= body.length || body[at] != '\n') return null;
            at++;
        }
    }
}
