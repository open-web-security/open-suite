package osertsuite.session;

import java.io.IOException;
import java.net.IDN;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipFile;

/** Domain names and the public-suffix boundary for response-derived cookies. No DNS lookups. */
final class CookieDomains {
    private CookieDomains() {}

    /** DNS names use one lossless ASCII form. Address literals stay host-only. */
    static String canonical(String host) {
        if (host == null || host.isEmpty()) return null;
        if (host.indexOf(':') >= 0) return host.toLowerCase(Locale.ROOT);
        try {
            String ascii = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
            // The transport keeps its hostname. IDNA 2003 deviation mappings
            // such as sharp-s to "ss" must not merge distinct endpoint names.
            if (!host.chars().allMatch(c -> c < 128)
                    && !IDN.toUnicode(ascii).toLowerCase(Locale.ROOT).equals(host.toLowerCase(Locale.ROOT))) return null;
            return ascii.isEmpty() || ascii.endsWith(".") ? null : ascii;
        } catch (IllegalArgumentException e) { return null; }
    }

    /** Unusual transport hostnames can keep a cookie, with no authority over another host. */
    static String hostIdentity(String host) {
        if (host == null || host.isBlank()) return null;
        String canonical = canonical(host);
        return canonical != null ? canonical : host.toLowerCase(Locale.ROOT);
    }

    static boolean address(String host) { return host.indexOf(':') >= 0 || host.matches("[0-9.]+"); }

    static boolean publicSuffix(String domain) { return RuntimeRules.VALUE.publicSuffix(domain); }

    private static final class RuntimeRules {
        static final Rules VALUE = load(Path.of(System.getProperty("java.home"), "lib", "security", "public_suffix_list.dat"));
    }

    /**
     * OpenJDK/Temurin ships its maintained PSL as a UTF-8 ZIP, one entry per TLD.
     * Each rule starts with 0 (ICANN) or 1 (private). Both protect independent sites.
     * Keep this file in packaged runtimes. An absent or unfamiliar list restricts
     * learned cookies to their response host until a supported runtime is available.
     */
    static Rules load(Path file) {
        Set<String> exact = new HashSet<>(), wildcard = new HashSet<>(), exceptions = new HashSet<>();
        int bytes = 0;
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                byte[] data;
                try (var in = zip.getInputStream(entry)) { data = in.readNBytes(1024 * 1024 + 1); }
                bytes += data.length;
                if (data.length > 1024 * 1024 || bytes > 4 * 1024 * 1024) throw new IOException("Oversize suffix list");
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
                // A runtime built on Windows may end its lines with a carriage return: either ending is a line.
                for (String line : text.split("\r?\n")) {
                    if (line.isEmpty()) continue;
                    if (line.charAt(0) != 0 && line.charAt(0) != 1) throw new IOException("Unknown suffix list format");
                    String rule = line.substring(1);
                    Set<String> into = exact;
                    if (rule.startsWith("!")) { into = exceptions; rule = rule.substring(1); }
                    else if (rule.startsWith("*.")) { into = wildcard; rule = rule.substring(2); }
                    rule = canonical(rule);
                    if (rule == null || address(rule)) throw new IOException("Invalid suffix rule");
                    into.add(rule);
                }
            }
            if (exact.isEmpty() && wildcard.isEmpty()) throw new IOException("Empty suffix list");
            return new Rules(Set.copyOf(exact), Set.copyOf(wildcard), Set.copyOf(exceptions), true);
        } catch (IOException | SecurityException e) {
            return new Rules(Set.of(), Set.of(), Set.of(), false);
        }
    }

    /** Only equality with the effective suffix is needed, rather than extracting a registrable domain. */
    record Rules(Set<String> exact, Set<String> wildcard, Set<String> exceptions, boolean available) {
        boolean publicSuffix(String domain) {
            if (!available) return true;  // without a list, no response may broaden its host scope
            if (exceptions.contains(domain)) return false;
            int dot = domain.indexOf('.');
            return dot < 0 || exact.contains(domain) || wildcard.contains(domain.substring(dot + 1));
        }
    }
}
