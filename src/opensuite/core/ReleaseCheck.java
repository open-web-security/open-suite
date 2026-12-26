package opensuite.core;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether a newer release is out, told from a small file the project signs.
 *
 * <p>Each release carries {@code release.txt}: a first line naming the release, then the SHA-256 of each of its files, and beside
 * it {@code release.txt.sig}, the project's Ed25519 signature of those bytes. The key that signs is kept by the project and is not
 * on the site the files are fetched from, so someone who can change what that site serves still cannot name a release of their
 * own: nothing in the file is believed until the signature has been checked against the key held here.
 *
 * <p>The two files are fetched with the suite's own client, so the upstream proxy, the DNS settings and "Drop all out-of-scope
 * requests" hold for this request as for any other. Nothing is downloaded but those two files, and nothing is installed.
 */
public final class ReleaseCheck {

    private ReleaseCheck() {}

    /** The project's release key (Ed25519), as its X.509 encoding in Base64. */
    static final String PROJECT_KEY = "MCowBQYDK2VwAyEAGlD9YViqSnqQ5fdCv4yEZG6atsIe49nv2i0TWnZOorE=";

    /** Where the latest release's files are, without the file's name. */
    public static final String LATEST = "https://github.com/open-web-security/open-suite/releases/latest/download/";

    /** The page a person downloads a release from. */
    public static final String DOWNLOAD_PAGE = "https://github.com/open-web-security/open-suite/releases/latest";

    /** The most either file may hold: a release has a handful of lines. */
    static final int MOST_BYTES = 16 * 1024;

    private static final Pattern TAG = Pattern.compile("\\d{8}-\\d{6}");
    private static final Pattern FIRST = Pattern.compile("open-suite (\\d{8}-\\d{6})");
    private static final Pattern FILE = Pattern.compile("([0-9a-f]{64})  ([A-Za-z0-9][A-Za-z0-9._-]{0,99})");

    /** A release as its signed file names it: its tag, and the SHA-256 of each file by the file's name. */
    public record Release(String tag, Map<String, String> files) {}

    /** What a check found. */
    public enum Kind { NEWER, CURRENT, UNKNOWN }

    /**
     * The answer of a check: a newer release (its tag), nothing newer (the latest's tag), or the reason nothing could be told.
     */
    public record Outcome(Kind kind, String tag, String reason) {
        static Outcome unknown(String reason) { return new Outcome(Kind.UNKNOWN, "", reason); }
    }

    /** The project's key. */
    public static PublicKey projectKey() {
        try {
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(PROJECT_KEY)));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("the release key cannot be read", e);
        }
    }

    /**
     * The release a signed file names. The signature is checked first, over the bytes exactly as they came, and nothing in them
     * is read before it holds.
     *
     * @param text      the bytes of {@code release.txt}
     * @param signature the bytes of {@code release.txt.sig}: the signature in Base64, on one line
     * @throws IllegalArgumentException with the reason, when the signature does not hold or the file is not a release's
     */
    public static Release read(byte[] text, byte[] signature, PublicKey key) {
        if (text == null || signature == null) throw new IllegalArgumentException("a file is missing");
        if (text.length > MOST_BYTES || signature.length > MOST_BYTES) throw new IllegalArgumentException("a file is larger than a release's");
        byte[] sig;
        try {
            sig = Base64.getDecoder().decode(new String(signature, StandardCharsets.ISO_8859_1).trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("the signature is not Base64");
        }
        boolean holds;
        try {
            Signature check = Signature.getInstance("Ed25519");
            check.initVerify(key);
            check.update(text);
            holds = check.verify(sig);
        } catch (GeneralSecurityException e) {
            holds = false;
        }
        if (!holds) throw new IllegalArgumentException("the signature is not the project's");

        String[] lines = new String(text, StandardCharsets.UTF_8).split("\n", -1);
        Matcher first = FIRST.matcher(lines[0]);
        if (!first.matches()) throw new IllegalArgumentException("the file does not name a release");
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isEmpty() && i == lines.length - 1) break;   // the file ends with a newline
            Matcher file = FILE.matcher(lines[i]);
            if (!file.matches()) throw new IllegalArgumentException("line " + (i + 1) + " is not a file's checksum");
            files.put(file.group(2), file.group(1));
        }
        return new Release(first.group(1), java.util.Collections.unmodifiableMap(files));
    }

    /**
     * Whether the release tagged {@code tag} is later than the build {@code mine}. A tag is a UTC time, so the later sorts higher.
     * A build with no release tag of its own (a development build) is never told it is behind.
     */
    public static boolean newer(String tag, String mine) {
        if (tag == null || mine == null) return false;
        if (!TAG.matcher(tag).matches() || !TAG.matcher(mine).matches()) return false;
        return tag.compareTo(mine) > 0;
    }

    /** Ask the project's release site whether a release later than {@code mine} is out. */
    public static Outcome check(String mine) {
        return check(LATEST, projectKey(), mine);
    }

    /**
     * Fetch {@code release.txt} and its signature from under {@code base}, check them against {@code key}, and compare.
     * Never throws: what went wrong is the outcome's reason.
     */
    public static Outcome check(String base, PublicKey key, String mine) {
        try {
            byte[] text = fetch(base + "release.txt");
            byte[] sig = fetch(base + "release.txt.sig");
            Release latest = read(text, sig, key);
            return new Outcome(newer(latest.tag(), mine) ? Kind.NEWER : Kind.CURRENT, latest.tag(), "");
        } catch (IllegalArgumentException e) {
            return Outcome.unknown(e.getMessage());
        } catch (RuntimeException e) {
            return Outcome.unknown(String.valueOf(e));
        }
    }

    /** One small file by GET, following the site's redirects to where it keeps its files. */
    private static byte[] fetch(String url) {
        HttpService service = HttpService.parse(url);
        java.net.URI at = java.net.URI.create(url);
        if (service == null) throw new IllegalArgumentException("not an address: " + url);
        String path = at.getRawPath() == null || at.getRawPath().isEmpty() ? "/" : at.getRawPath();
        if (at.getRawQuery() != null) path += "?" + at.getRawQuery();
        boolean usual = service.port() == (service.secure() ? 443 : 80);
        HttpMessage request = new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: " + service.host() + (usual ? "" : ":" + service.port())
                + "\r\nUser-Agent: OpenSuite\r\nAccept: */*\r\nConnection: close\r\n\r\n"));
        HttpClient.Options options = new HttpClient.Options();
        options.followRedirects = true;
        options.maxRedirects = 5;
        options.handlers = false;       // the suite's own errand, not the tester's traffic
        options.platformAuth = false;   // no saved credentials are offered to it
        options.keepAlive = false;
        options.connectTimeoutMs = 10_000;
        options.readTimeoutMs = 15_000;
        HttpClient.Result result = new HttpClient().send(service, request, options);
        if (result == null || !result.ok()) {
            String why = result == null || result.error.isEmpty() ? "no answer" : result.error;
            throw new IllegalArgumentException("the release site could not be reached (" + why + ")");
        }
        int status = result.response.statusCode();
        if (status != 200) throw new IllegalArgumentException("the release site answered " + status);
        byte[] body = result.response.body();
        if (body.length > MOST_BYTES) throw new IllegalArgumentException("a file is larger than a release's");
        return body;
    }
}
