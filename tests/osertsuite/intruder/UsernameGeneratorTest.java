package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** The username generator payload type: the forms made from names and email addresses, and what it skips. */
public final class UsernameGeneratorTest {

    private static List<String> make(String... lines) { return UsernameGenerator.usernames(List.of(lines), false, 100_000); }

    public void run() {
        Harness.suite("intruder username generator");

        Harness.test("a first and last name make the usual forms, each once", () -> {
            List<String> out = make("Jane Smith");
            for (String want : new String[]{ "janesmith", "jane.smith", "jane_smith", "jane-smith", "smithjane", "smith.jane",
                    "jsmith", "j.smith", "j_smith", "janes", "jane.s", "smithj", "smith.j", "js", "jane", "smith" })
                Expect.isTrue(out.contains(want), "has " + want);
            Expect.equal(out.size(), new java.util.HashSet<>(out).size(), "no form twice");
            Expect.equal(out.get(0), "janesmith", "the first form is first");
        });

        Harness.test("\"Smith, Jane\" and \"Jane Smith\" are the same person", () -> {
            Expect.equal(make("Smith, Jane"), make("Jane Smith"), "last name first");
            Expect.equal(make("Jane Q. Smith"), make("Jane Smith"), "a middle name is not used: the first and last word only");
        });

        Harness.test("an email address is read by its part before the @", () -> {
            List<String> out = make("john.doe@example.com");
            Expect.isTrue(out.contains("jdoe") && out.contains("johndoe") && out.contains("doe.john"), "forms from john and doe");
            for (String s : out) Expect.isFalse(s.contains("@"), "the domain is left off: " + s);
            List<String> kept = UsernameGenerator.usernames(List.of("john.doe@example.com", "Jane Smith"), true, 100_000);
            Expect.isTrue(kept.contains("jdoe@example.com"), "the domain is put back");
            Expect.isTrue(kept.contains("jsmith") && !kept.contains("jsmith@example.com"), "a name has no domain to put back");
            Expect.isTrue(make("admin@example.com").equals(List.of("admin")), "an address of one word makes that word");
            Expect.equal(UsernameGenerator.usernames(List.of("admin@example.com"), true, 10), List.of("admin@example.com"), "…with its domain when kept");
        });

        Harness.test("a tag after a + is not part of the name, and a comma form reads the last word as the last name", () -> {
            Expect.equal(make("jane.smith+shop@example.com"), make("jane.smith@example.com"), "jane.smith+shop is jane.smith's address");
            Expect.isTrue(make("+tag@example.com", "+@example.com").size() <= 1, "an address that is only a tag makes no name from it");
            Expect.equal(make("Berg, Jan"), make("Jan Berg"), "last name first");
            Expect.equal(make("van der Berg, Jan"), make("Jan van der Berg"), "both orders agree on the last name: berg");
            Expect.equal(make("Berg, Jan, Dr"), make("Jan Berg"), "more commas are ignored");
        });

        Harness.test("one word makes itself, and a blank or unusable line makes nothing", () -> {
            Expect.equal(make("Admin"), List.of("admin"), "one word");
            Expect.isTrue(make("Lee Lee").contains("lee.lee"), "two equal words are still a first and a last name");
            Expect.isTrue(make("", "   ", "\t", "@example.com", ",", " , ").isEmpty(), "blank, address without a name, stray commas");
            Expect.equal(make("jane@"), List.of("jane"), "an address with nothing after the @");
        });

        Harness.test("the same person on two lines is made once; names are lower-cased with any letters kept", () -> {
            Expect.equal(make("Jane Smith", "JANE SMITH", "jane.smith@x.org").size(), make("Jane Smith").size(), "one person");
            List<String> out = make("Zoë Müller");
            Expect.isTrue(out.contains("zoë.müller") && out.contains("zmüller"), "accented letters stay: " + out);
            List<String> deseret = make("𐐀ne Smith");     // a capital outside the basic plane; lower case is 𐐨
            Expect.isTrue(deseret.contains("𐐨.smith") && deseret.contains("𐐨nesmith"), "lower-cased, and the initial is a whole character: " + deseret);
            for (String u : deseret) Expect.isTrue(u.codePoints().noneMatch(cp -> cp >= 0xD800 && cp <= 0xDFFF), "no half of a surrogate pair in " + u);
            Expect.equal(make("😀 Smith"), List.of("smith"), "an emoji is not a name");
            Expect.isTrue(make("İstanbul Smith").contains("i̇stanbulsmith"), "a letter that is two in lower case keeps both: " + make("İstanbul Smith").get(0));
            Expect.equal(make("{last} Smith").get(0), "{last}smith", "a name that looks like a field of the template is a name");
        });

        Harness.test("many lines stop at the limit", () -> {
            java.util.ArrayList<String> lines = new java.util.ArrayList<>();
            for (int i = 0; i < 20_000; i++) lines.add("first" + i + " last" + i);
            Expect.equal(UsernameGenerator.usernames(lines, false, 1000).size(), 1000, "capped");
            Expect.equal(UsernameGenerator.usernames(lines, false, 0).size(), 0, "a cap of 0");
            List<String> few = UsernameGenerator.usernames(List.of("Jane Smith", "John Doe"), false, 20);
            Expect.equal(few.size(), 20, "a line that straddles the cap is cut where the cap falls");
            Expect.equal(few.subList(0, 18), make("Jane Smith"), "…after the whole of the lines before it, in order");
            Expect.equal(few.get(18), "johndoe", "…and the start of the next");
        });

        Harness.test("the payload type lists CRLF and LF lines alike and counts what it makes", () -> {
            UsernameGenerator g = new UsernameGenerator();
            for (java.awt.Component c : allOf(g.config())) if (c instanceof javax.swing.JTextArea a) a.setText("Jane Smith\r\nJohn Doe\nbob");
            Expect.equal(g.count(), g.generate().size(), "count matches generate");
            Expect.isTrue(g.generate().contains("jdoe") && g.generate().contains("bob") && g.generate().contains("jsmith"), "every line is read");
            for (java.awt.Component c : allOf(g.config())) if (c instanceof javax.swing.JCheckBox k) k.setSelected(true);
            g.setBase(List.of());
            for (java.awt.Component c : allOf(g.config())) if (c instanceof javax.swing.JTextArea a) a.setText("john.doe@example.com\nJane Smith");
            Expect.isTrue(g.generate().contains("jdoe@example.com") && g.generate().contains("jsmith"), "keeping the domain through the payload type");
        });
    }

    private static List<java.awt.Component> allOf(java.awt.Container c) {
        List<java.awt.Component> out = new java.util.ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            out.add(k);
            if (k instanceof java.awt.Container kc) out.addAll(allOf(kc));
        }
        return out;
    }
}
