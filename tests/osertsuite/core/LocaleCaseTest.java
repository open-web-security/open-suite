package osertsuite.core;

import osertsuite.script.ScriptKind;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The computer's language changes nothing the suite decides. In Turkish a
 * capital I becomes a dotless i in lower case and a small i a dotted capital,
 * so a name folded with the language's rules stops matching its plain
 * spelling. Every fold in the suite uses the same rules everywhere.
 */
public final class LocaleCaseTest {

    private static void inTurkish(Runnable body) {
        Locale before = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try { body.run(); } finally { Locale.setDefault(before); }
    }

    private static HttpMessage message(String text) {
        return new HttpMessage(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    public void run() {
        Harness.suite("case and the computer's language");

        Harness.test("no source file folds case by the computer's language", () -> {
            Pattern bare = Pattern.compile("\\.to(Lower|Upper)Case\\(\\)");
            List<String> found = new ArrayList<>();
            for (String root : List.of("src", "engine-addon")) {
                Path dir = Path.of(root);
                if (!Files.isDirectory(dir)) continue;
                try (Stream<Path> files = Files.walk(dir)) {
                    for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                        List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
                        for (int i = 0; i < lines.size(); i++) if (bare.matcher(lines.get(i)).find()) found.add(f + ":" + (i + 1));
                    }
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            Expect.equal(found, List.of(), "every toLowerCase and toUpperCase names its rules (Locale.ROOT)");
        });

        Harness.test("in Turkish a multipart body, a link and a project file are still told", () -> inTurkish(() -> {
            HttpMessage req = message("POST /up HTTP/1.1\r\nHost: a\r\nContent-Type: MULTIPART/FORM-DATA; BOUNDARY=xx\r\n\r\n");
            Expect.isTrue(BodyEncoding.isMultipart(req), "a multipart type in capitals");
            Expect.isTrue(osertsuite.ui.StateIO.isProjectName("CLIENT.OSUITE"), "a project file named in capitals");
            HttpMessage page = message("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n"
                    + "<a href=\"JAVASCRIPT:void(0)\">x</a><a href=\"/real\">y</a>");
            String links = osertsuite.ui.MessageActions.linksIn(page, "http://site.example/");
            Expect.isFalse(links.toLowerCase(Locale.ROOT).contains("javascript"), "a script link in capitals is left out: " + links);
            Expect.isTrue(links.contains("/real"), "the real link is listed");
        }));

        Harness.test("in Turkish two spellings of a host are one server and one pass-through rule", () -> inTurkish(() -> {
            HttpService a = new HttpService("SITE.EXAMPLE", 443, true), b = new HttpService("site.example", 443, true);
            Expect.isTrue(a.equals(b), "the same server");
            Expect.equal(a.hashCode(), b.hashCode(), "filed together");
            Expect.isTrue(osertsuite.proxy.TlsPassThrough.matches(List.of("*.BILLING.EXAMPLE"), "api.billing.example", 443),
                    "a rule in capitals covers the host in small letters");
        }));

        Harness.test("in Turkish the script folders keep their plain names, and an old one is moved", () -> inTurkish(() -> {
            Expect.equal(ScriptKind.FILTER.dir(), "filter", "the filter folder");
            Expect.equal(ScriptKind.CUSTOM_ACTION.dir(), "custom-action", "the custom action folder");
            try {
                Path root = Files.createTempDirectory("locale-scripts");
                Path old;
                try {
                    old = Files.createDirectories(root.resolve("f\u0131lter"));
                } catch (java.nio.file.InvalidPathException e) {
                    // This system's file names cannot hold the letter, so no such folder was ever made here.
                    Expect.equal(ScriptKind.FILTER.dir(root), root.resolve("filter"), "the plain folder is named all the same");
                    return;
                }
                Files.writeString(old.resolve("mine.java"), "return true;");
                Path now = ScriptKind.FILTER.dir(root);
                Expect.isTrue(Files.isRegularFile(now.resolve("mine.java")), "the script is under the plain name");
                Expect.isFalse(Files.exists(old), "the old folder is gone");
                Files.createDirectories(root.resolve("custom-act\u0131on"));
                Files.writeString(Files.createDirectories(root.resolve("custom-action")).resolve("kept.java"), "x");
                ScriptKind.CUSTOM_ACTION.dir(root);
                Expect.isTrue(Files.isDirectory(root.resolve("custom-act\u0131on")), "a folder already there is not written over");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }));
    }
}
