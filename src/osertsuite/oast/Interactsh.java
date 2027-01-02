package osertsuite.oast;

import osertsuite.core.JsonValue;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * A client for an interactsh out-of-band collaborator server.
 *
 * <p>This is the same protocol Nuclei uses. We register an RSA public key and a
 * correlation id with the server, mint payload hostnames under that id, and
 * poll for any DNS, HTTP or SMTP callbacks a target made to them. The server
 * returns interactions encrypted to our public key, so even a public server
 * cannot read the contents of what a target sent back.
 *
 * <p>Server choice is the tester's: a public instance such as {@code oast.pro}
 * is the default and needs nothing set up, or a self-hosted instance can be
 * named when an engagement forbids any target data leaving through a third
 * party. The protocol is identical either way.
 *
 * <p>The crypto has to match the server exactly or nothing decrypts: RSA-OAEP
 * with SHA-256 for both the digest and the mask (Java defaults the mask to
 * SHA-1, so it is set explicitly), and AES-CFB for the data.
 */
public final class Interactsh {

    /**
     * The characters a server looks for a payload by. The first part of a payload's name, which says whose it is, is
     * written in one alphabet and the second, which tells one payload from another, in a second; a server that checks
     * them (Interactsh 1.4 and later does) answers a name written otherwise and records nothing for it.
     */
    static final String CORRELATION_CHARS = "0123456789abcdefghijklmnopqrstuv";
    static final String NONCE_CHARS = "ybndrfg8ejkmcpqxot1uwisza345h769";
    private static final int CORRELATION_LEN = 20;
    private static final int NONCE_LEN = 13;

    private final String serverUrl;        // e.g. https://oast.pro
    private final String serverHost;       // e.g. oast.pro
    private final String token;            // optional auth token, may be empty
    private final String correlationId;
    private final String secret;
    private final KeyPair keyPair;
    private final SecureRandom rng = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(CONNECT_SECONDS)).build();

    /** How long a server is given to answer the first time. One that is down should not hold everything up. */
    static final int CONNECT_SECONDS = 8;

    private volatile boolean registered;

    public Interactsh(String serverUrl, String token) throws Exception {
        String s = (serverUrl == null || serverUrl.isBlank()) ? "https://oast.pro" : serverUrl.trim();
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        this.serverUrl = s;
        this.serverHost = URI.create(s).getHost();
        this.token = token == null ? "" : token.trim();
        this.correlationId = random(CORRELATION_LEN, CORRELATION_CHARS);
        this.secret = UUID.randomUUID().toString();
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        this.keyPair = g.generateKeyPair();
    }

    public String serverHost()    { return serverHost; }
    public String serverUrl()     { return serverUrl; }

    private volatile String pollLocation = "";
    private volatile boolean pollPlainHttp;

    /**
     * Poll somewhere other than the server's own address (empty for the server
     * itself), and over plain HTTP when asked: for a private server whose
     * polling endpoint sits on another host or has no certificate.
     */
    public void pollAt(String location, boolean plainHttp) {
        this.pollLocation = location == null ? "" : location.trim();
        this.pollPlainHttp = plainHttp;
    }

    /** Where interactions are fetched from. */
    String pollBase() {
        String base = pollLocation.isEmpty() ? serverUrl : pollLocation;
        if (!base.contains("://")) base = "https://" + base;
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (pollPlainHttp && base.startsWith("https://")) base = "http://" + base.substring("https://".length());
        return base;
    }
    public String correlationId() { return correlationId; }
    public boolean isRegistered() { return registered; }

    // ---- registration ------------------------------------------------------

    /** Register our public key with the server. Must succeed before polling. */
    public void register() throws Exception {
        String pubPem = publicKeyPem();
        String body = "{"
                + "\"public-key\":\"" + Base64.getEncoder().encodeToString(pubPem.getBytes()) + "\","
                + "\"secret-key\":\"" + secret + "\","
                + "\"correlation-id\":\"" + correlationId + "\""
                + "}";
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(serverUrl + "/register"))
                .timeout(Duration.ofSeconds(CONNECT_SECONDS))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (!token.isEmpty()) b.header("Authorization", token);
        HttpResponse<java.io.InputStream> r = http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        byte[] answer = readCapped(r.body(), answerLimit(), answerMillis);
        if (answer == null) {
            throw new IllegalStateException("registration failed: the response is larger than "
                    + size(answerLimit()));
        }
        if (r.statusCode() != 200) {
            throw new IllegalStateException("registration failed: HTTP " + r.statusCode() + " " + shown(answer));
        }
        registered = true;
    }

    private String publicKeyPem() {
        String b64 = Base64.getMimeEncoder(64, new byte[]{'\n'})
                .encodeToString(keyPair.getPublic().getEncoded());
        return "-----BEGIN PUBLIC KEY-----\n" + b64 + "\n-----END PUBLIC KEY-----\n";
    }

    // ---- payloads -----------------------------------------------------------

    /**
     * A fresh payload hostname. The correlation id prefix lets the server route
     * the interaction to us; the random nonce suffix lets a check recognise its
     * own callback. Returns the bare host, so a check can build a URL, a JNDI
     * string or anything else from it.
     */
    public String newPayloadHost() {
        return newPayloadHost(null);
    }

    /** A correlation payload with optional DNS-label-safe custom data for the tester. */
    public String newPayloadHost(String customData) {
        String nonce = random(NONCE_LEN, NONCE_CHARS);
        if (customData != null && !customData.isEmpty()) {
            if (customData.length() > 29 || !customData.matches("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?")) {
                throw new IllegalArgumentException("Custom data must be a DNS label of at most 29 characters.");
            }
            nonce += "-" + customData.toLowerCase(java.util.Locale.ROOT);
        }
        return correlationId + nonce + "." + serverHost;
    }

    /** How long a server may take to begin its answer, or stay silent in the middle of it. */
    static final long ANSWER_MILLIS = 30_000;
    /** The slowest an answer may come once that time is spent: bytes for each second, on the whole. A line that carries less is not one a poll can be read over. */
    static final long LEAST_BYTES_A_SECOND = 16 * 1024;
    /** How much of an answer's text a failure shows, so a server cannot fill the status or the log. */
    static final int MOST_SHOWN = 200;

    private static volatile long answerMillis = ANSWER_MILLIS;

    /** The most an answer of the server may hold: the suite's own limit on a body, as it always was. A poll that brings many interactions is not dropped for its size. */
    static long answerLimit() { return Math.min(Integer.MAX_VALUE - 9, osertsuite.core.HttpClient.bodyLimit()); }

    private static final java.util.concurrent.ScheduledExecutorService WATCHDOG =
            java.util.concurrent.Executors.newScheduledThreadPool(2, r -> { Thread t = new Thread(r, "oast-answer-watchdog"); t.setDaemon(true); return t; });

    /**
     * What {@code in} holds, closing it; or null when it holds more than {@code limit} bytes, in which
     * case no more than one byte past the limit has been read. The time an answer may take grows with
     * what has arrived: {@code millis}, and a second more for every {@link #LEAST_BYTES_A_SECOND} bytes.
     * So a large answer on a slow line is read to its end, and a server that stops sending, or sends a
     * byte at a time, is cut off: the request's own timeout ends when the headers have come, and a read
     * has none.
     *
     * @throws java.io.IOException when the answer does not arrive in time, or the stream fails
     */
    static byte[] readCapped(java.io.InputStream in, long limit, long millis) throws java.io.IOException {
        if (limit < 0 || limit > Integer.MAX_VALUE - 9) throw new IllegalArgumentException("limit " + limit);
        java.util.concurrent.atomic.AtomicBoolean late = new java.util.concurrent.atomic.AtomicBoolean(), done = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicLong got = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.ScheduledFuture<?>> cut = new java.util.concurrent.atomic.AtomicReference<>();
        long began = System.nanoTime();
        Runnable[] check = new Runnable[1];
        check[0] = () -> {
            if (done.get()) return;
            long allowed = millis + got.get() * 1000 / LEAST_BYTES_A_SECOND, spent = (System.nanoTime() - began) / 1_000_000;
            if (spent < allowed) { cut.set(WATCHDOG.schedule(check[0], allowed - spent, java.util.concurrent.TimeUnit.MILLISECONDS)); return; }
            late.set(true);
            try { in.close(); } catch (java.io.IOException ignored) { }
        };
        cut.set(WATCHDOG.schedule(check[0], millis, java.util.concurrent.TimeUnit.MILLISECONDS));
        try (in) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            while (out.size() <= limit) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, limit + 1 - out.size()));
                if (n < 0) break;
                out.write(buf, 0, n);
                got.addAndGet(n);
            }
            if (late.get()) throw new java.io.IOException(lateText(millis));
            return out.size() > limit ? null : out.toByteArray();
        } catch (java.io.IOException e) {
            if (late.get()) throw new java.io.IOException(lateText(millis), e);
            throw e;
        } finally {
            done.set(true);
            java.util.concurrent.ScheduledFuture<?> f = cut.get();
            if (f != null) f.cancel(false);
        }
    }

    private static String lateText(long millis) {
        return "the server did not finish its answer in time: after " + within(millis) + " it has to come at " + (LEAST_BYTES_A_SECOND >> 10) + " KB a second or more";
    }

    private static String within(long millis) { return millis >= 1000 ? (millis / 1000) + " seconds" : millis + " ms"; }

    /** The size of a limit, for a message. */
    private static String size(long bytes) { return bytes >= 1 << 20 ? (bytes >> 20) + " MB" : Math.max(1, bytes >> 10) + " KB"; }

    /** For tests: how long a server is given to send an answer; the default is restored with {@link #ANSWER_MILLIS}. */
    static void answerWithin(long millis) { answerMillis = millis; }

    /** What an answer says, for a failure: no more than {@link #MOST_SHOWN} characters, with line breaks and other control characters made spaces. */
    static String shown(byte[] answer) {
        String text = new String(answer, 0, Math.min(answer.length, MOST_SHOWN * 4), java.nio.charset.StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length() && sb.length() < MOST_SHOWN; i++) {
            char c = text.charAt(i);
            sb.append(Character.isISOControl(c) ? ' ' : c);
        }
        return sb.toString().strip() + (text.length() > MOST_SHOWN ? "..." : "");
    }

    // ---- polling ------------------------------------------------------------

    /** Poll for new interactions, decrypt them, and return them. */
    public List<Interaction> poll() throws Exception { return poll(true); }

    /** What a server answers a poll with once it no longer holds the registration: after a restart, or when it has let it go. */
    public static final String FORGOTTEN = "could not get correlation-id from cache";

    private List<Interaction> poll(boolean registerAgain) throws Exception {
        List<Interaction> out = new ArrayList<>();
        if (!registered) return out;
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(
                pollBase() + "/poll?id=" + correlationId + "&secret=" + secret))
                .timeout(Duration.ofSeconds(15)).GET();
        if (!token.isEmpty()) b.header("Authorization", token);
        HttpResponse<java.io.InputStream> r = http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        // A refusal is said, not read as "nothing new": a server that no longer knows this client, or has
        // moved on, would otherwise be polled in silence for ever. The answer is read within its limit and time,
        // and past the limit the batch is refused whole, as one that would not fit in memory is not one to parse.
        if (r.statusCode() != 200) {
            byte[] why = readCapped(r.body(), MOST_SHOWN * 4L, answerMillis);
            // A server that has forgotten this client is told of it again, under the same identifiers, so that the payloads
            // already handed out go on being recorded. Once for each poll: one that still says so is a refusal like any other.
            if (registerAgain && why != null && new String(why, java.nio.charset.StandardCharsets.ISO_8859_1).contains(FORGOTTEN)) {
                register();
                return poll(false);
            }
            throw new java.io.IOException("poll refused: HTTP " + r.statusCode() + (why == null ? "" : " " + shown(why)));
        }
        byte[] answer = readCapped(r.body(), answerLimit(), answerMillis);
        if (answer == null) throw new java.io.IOException("poll answer is larger than " + size(answerLimit()) + " and was not read");

        JsonValue root;
        byte[] aesKey;
        JsonValue dataV;
        try {
            root = JsonValue.parse(new String(answer, java.nio.charset.StandardCharsets.UTF_8));
            JsonValue aesKeyV = root.get("aes_key");
            dataV = root.get("data");
            if (aesKeyV == null || !aesKeyV.isString() || dataV == null || !dataV.isArray()) return out;
            aesKey = rsaOaepDecrypt(Base64.getDecoder().decode(aesKeyV.asString()));
        } catch (Exception badBatch) {
            // An undecryptable batch key (or unparseable poll body) drops
            // this batch only, as one bad record below does, instead of
            // throwing out of poll() every five seconds against the same
            // server response.
            return out;
        }
        for (JsonValue item : dataV.asArray()) {
            if (!item.isString()) continue;
            try {
                byte[] blob = Base64.getDecoder().decode(item.asString());
                String json = aesDecrypt(aesKey, blob);
                Interaction in = parseInteraction(json);
                if (in != null) out.add(in);
            } catch (Exception ignore) {
                // one bad record must not drop the rest
            }
        }
        return out;
    }

    private static Interaction parseInteraction(String json) {
        JsonValue v = JsonValue.parse(json);
        if (v == null || !v.isObject()) return null;
        return new Interaction(
                str(v, "protocol"),
                firstNonEmpty(str(v, "full-id"), str(v, "unique-id")),
                str(v, "remote-address"),
                str(v, "timestamp"),
                str(v, "raw-request"),
                str(v, "raw-response"),
                str(v, "q-type"));
    }

    private static String str(JsonValue o, String key) {
        JsonValue v = o.get(key);
        return v != null && v.isString() ? v.asString() : "";
    }

    private static String firstNonEmpty(String a, String b) {
        return a != null && !a.isEmpty() ? a : b;
    }

    // ---- crypto -------------------------------------------------------------

    private byte[] rsaOaepDecrypt(byte[] ciphertext) throws Exception {
        Cipher c = Cipher.getInstance("RSA/ECB/OAEPPadding");
        // The server uses SHA-256 for both the OAEP digest and the MGF1 mask.
        // Java's default mask is SHA-1, which would fail to decrypt, so set both.
        OAEPParameterSpec spec = new OAEPParameterSpec(
                "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
        c.init(Cipher.DECRYPT_MODE, keyPair.getPrivate(), spec);
        return c.doFinal(ciphertext);
    }

    private static String aesDecrypt(byte[] key, byte[] ivAndData) throws Exception {
        byte[] iv = new byte[16];
        System.arraycopy(ivAndData, 0, iv, 0, 16);
        byte[] ct = new byte[ivAndData.length - 16];
        System.arraycopy(ivAndData, 16, ct, 0, ct.length);
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");   // matches the server
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return new String(c.doFinal(ct));
    }

    /** {@code len} characters of an alphabet, the first a letter so that the name is always a host name's. */
    private String random(int len, String alphabet) {
        StringBuilder sb = new StringBuilder(len);
        char first;
        do { first = alphabet.charAt(rng.nextInt(alphabet.length())); } while (!Character.isLetter(first));
        sb.append(first);
        for (int i = 1; i < len; i++) sb.append(alphabet.charAt(rng.nextInt(alphabet.length())));
        return sb.toString();
    }
}
