package osertsuite.mcp;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpClient;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.function.Predicate;

import static osertsuite.core.Json.quote;

/** Presents captured text directly and preserves binary bytes separately. */
final class McpContent {
    private McpContent() {}

    static String message(HttpMessage message) {
        if (message == null) return "null";
        Body body = decodeBody(message);
        String wireBody = body.decoded()
                ? ",\"wireBodyBase64\":" + quote(Base64.getEncoder().encodeToString(message.body())) : "";
        return "{\"headers\":" + quote(message.headerText()) + ",\"body\":"
                + payload(body.bytes(), textCharset(message, body.decoded())) + wireBody + "}";
    }

    private record Body(byte[] bytes, boolean decoded) {}

    private static Body decodeBody(HttpMessage message) {
        byte[] wireBody = message.body();
        String encoding = message.header("Content-Encoding");
        if (encoding != null && !encoding.isBlank() && !"identity".equalsIgnoreCase(encoding.trim())) {
            int maxDecodedBytes = (int) Math.min(64L << 20, HttpClient.unpackLimit());
            try {
                byte[] decoded = HttpClient.decodeBody(encoding, wireBody, maxDecodedBytes);
                if (decoded != null) return new Body(decoded, true);
            } catch (IOException | RuntimeException | LinkageError ignored) {
                // Keep malformed, unknown, or oversized encodings byte-for-byte as captured.
            }
        }
        return new Body(wireBody, false);
    }

    private static Charset textCharset(HttpMessage message, boolean contentDecoded) {
        String encoding = message.header("Content-Encoding");
        if (!contentDecoded && encoding != null && !encoding.isBlank() && !"identity".equalsIgnoreCase(encoding.trim())) return null;
        String declared = message.charsetName();
        if (!declared.isEmpty()) {
            try { return Charset.forName(declared); }
            catch (IllegalArgumentException ignored) { return null; }
        }
        String type = message.header("Content-Type");
        if (type == null || type.isBlank()) return StandardCharsets.UTF_8;
        String media = type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (media.startsWith("text/") || media.endsWith("/json") || media.endsWith("+json")
                || media.endsWith("/xml") || media.endsWith("+xml") || media.endsWith("/javascript")
                || media.equals("application/x-www-form-urlencoded") || media.equals("application/octet-stream")
                || media.equals("application/binary")) return StandardCharsets.UTF_8;
        return null;
    }

    static String payload(byte[] bytes, Charset charset) {
        String text = decodedText(bytes, charset);
        return text == null ? "{\"base64\":" + quote(Base64.getEncoder().encodeToString(bytes)) + "}"
                : "{\"text\":" + quote(text) + "}";
    }

    private static String decodedText(byte[] bytes, Charset charset) {
        if (bytes.length == 0) return "";
        if (charset != null) {
            try {
                String text = charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                boolean binary = text.codePoints().anyMatch(c -> Character.isISOControl(c)
                        && c != '\t' && c != '\n' && c != '\r');
                if (!binary) return text;
            } catch (CharacterCodingException ignored) {
                // Preserve the original bytes when the declared charset cannot decode them.
            }
        }
        return null;
    }

    static boolean matches(Predicate<String> filter, HttpMessage message) {
        if (message == null) return false;
        if (filter.test(message.headerText())) return true;
        Body body = decodeBody(message);
        String text = decodedText(body.bytes(), textCharset(message, body.decoded()));
        return text != null && filter.test(text);
    }

    static boolean matches(Predicate<String> filter, osertsuite.core.WebSocketMessage frame) {
        if (frame.op != osertsuite.core.WebSocketMessage.Op.TEXT) {
            return filter.test(Base64.getEncoder().encodeToString(frame.payload()));
        }
        String text = decodedText(frame.payload(), StandardCharsets.UTF_8);
        return text != null && filter.test(text);
    }
}
