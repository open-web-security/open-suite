package osertsuite.script;

import java.io.IOException;

import osertsuite.core.Debug;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;

/**
 * A response as a check reads it: the body decoded and never beyond a size
 * limit. The decoding is {@link HttpClient#decodeBody}, the one the rest of the
 * suite uses; what is added here is the copy, so that the stored response is
 * never changed, and the limit.
 */
final class BodyDecoder {

    /** @param tooLarge the body, decoded, is over the limit; {@code message} is then not to be checked */
    record Decoded(HttpMessage message, boolean tooLarge) {}

    private BodyDecoder() { }

    /**
     * @return the response itself when there is nothing to decode (the caller copies what it keeps), or a decoded
     *         copy without Content-Encoding. A body that will not decode is given as received.
     */
    static Decoded decode(HttpMessage response, int maxBytes) {
        int length = response.length() - response.bodyOffset();   // without copying the body
        if (length <= 0) return new Decoded(response, false);       // nothing to decode: a HEAD reply, a 304
        byte[] body = response.body();
        try {
            byte[] plain = HttpClient.decodeBody(response.header("Content-Encoding"), body, maxBytes);
            if (plain == null) return new Decoded(response, length > maxBytes);
            HttpMessage copy = response.copy();
            copy.removeHeader("Content-Encoding");
            copy.setBody(plain);
            copy.setHeader("Content-Length", String.valueOf(plain.length));
            return new Decoded(copy, false);
        } catch (HttpClient.BodyTooLarge e) {
            return new Decoded(response, true);
        } catch (IOException | RuntimeException | LinkageError e) {
            Debug.log("a response body could not be decoded for the checks: " + e);
            return new Decoded(response, length > maxBytes);
        }
    }
}
