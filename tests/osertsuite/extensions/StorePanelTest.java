package osertsuite.extensions;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JTable;
import javax.swing.JTextField;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The extension store: the catalogue it reads, and what it shows of an add-on. */
public final class StorePanelTest {

    private static final String OWN = """
            # my own add-ons
            id: mine
            Name: My add-on
            authors: A. Tester
            description: Looks for teapots: short and stout.
            version: 3
            updated: 2026-12-01
            rating: 4.5
            popularity: lots
            features: finds teapots | | counts them
            usage: install it | scan
            note: only for kettles
            source: https://example.test/mine
            a line that is not one

            id: jwt
            name: JWT, my way

            name: No Number 7!

            description: neither a name nor an identifier
            """;

    private interface Visit { void to(Path home) throws Exception; }

    /** With a home folder of its own, holding this catalogue file when one is given. */
    private static void at(String catalogue, Visit visit) {
        String home = System.getProperty("user.home");
        try {
            Path tmp = Files.createTempDirectory("osertsuite-store");
            System.setProperty("user.home", tmp.toString());
            try {
                Files.createDirectories(Catalogue.userFile().getParent());
                if (catalogue != null) Files.writeString(Catalogue.userFile(), catalogue);
                visit.to(tmp);
            } finally {
                System.setProperty("user.home", home);
                try (var all = Files.walk(tmp)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
            }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static Catalogue.Entry entry(List<Catalogue.Entry> all, String id) {
        return all.stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow(() -> new AssertionError("no " + id));
    }

    /** What the store shows once this has been searched for. */
    private static String searched(StorePanel store, String words) {
        JTextField search = Screen.first(store, JTextField.class);
        Screen.onEdt(() -> { search.setText(words); return null; });
        return Screen.text(store);
    }

    public void run() {
        Harness.suite("extension store");

        Harness.test("every add-on in the built-in catalogue is named, described, listed once, and has a page", () -> {
            Set<String> ids = new HashSet<>();
            for (Catalogue.Entry x : Catalogue.builtIn()) {
                Expect.isTrue(ids.add(x.id()), x.id() + " is listed once");
                Expect.isFalse(x.name().isBlank() || x.description().isBlank() || x.authors().isBlank(), x.id() + " has its facts");
                Expect.isTrue(x.page().startsWith("https://") && !x.page().contains("_"), x.id() + " has a page: " + x.page());
            }
            Expect.equal(entry(Catalogue.builtIn(), "openapi").page(), "https://www.zaproxy.org/docs/desktop/addons/openapi-support/", "a page of another name");
            Expect.equal(entry(Catalogue.builtIn(), "zest").page(), "https://www.zaproxy.org/docs/desktop/addons/zest/", "a page of the add-on's own name");
        });

        Harness.test("the user's catalogue file is read, its entries added or put in place of built-in ones", () -> at(OWN, home -> {
            List<Catalogue.Entry> all = Catalogue.load();
            Expect.equal(all.size(), Catalogue.builtIn().size() + 2, "two more; the one without a name or an identifier is left out");
            Catalogue.Entry mine = entry(all, "mine");
            Expect.equal(mine.name(), "My add-on", "a key in either case");
            Expect.equal(mine.description(), "Looks for teapots: short and stout.", "a value with a colon in it");
            Expect.equal(mine.features(), List.of("finds teapots", "counts them"), "a list, without its empty parts");
            Expect.equal(mine.rating(), 4.5, "a number");
            Expect.equal(mine.popularity(), 0, "what is not a number is none");
            Expect.equal(entry(all, "jwt").name(), "JWT, my way", "in place of the built-in one");
            Expect.equal(entry(all, "no-number-7-").name(), "No Number 7!", "an identifier made from the name");
        }));

        Harness.test("without a catalogue file of the user's, the built-in list is the store", () -> at(null, home ->
                Expect.equal(Catalogue.load(), Catalogue.builtIn(), "the entries")));

        Harness.test("searching the store narrows the list and shows the first add-on it finds, with all its facts", () -> at(OWN, home -> {
            StorePanel store = Screen.onEdt(StorePanel::new);
            JTable list = Screen.first(store, JTable.class);
            Expect.equal(list.getRowCount(), Catalogue.load().size(), "everything at first");
            String card = searched(store, " TEAPOTS ");
            Expect.equal(list.getRowCount(), 1, "found by its description, in either case");
            Expect.equal(list.getValueAt(0, 1), "A. Tester", "its author");
            for (String fact : List.of("My add-on", "Looks for teapots", "2026-12-01", "finds teapots", "2.  scan", "Note: only for kettles",
                    "https://example.test/mine", "Not measured")) Expect.isTrue(card.contains(fact), "the card says \"" + fact + "\"");
            Expect.isTrue(Screen.button(store, "Install").isEnabled(), "it can be installed");
            Expect.isTrue(searched(store, "nothing is called this").contains("Select an extension"), "no card when nothing is found");
            Expect.equal(list.getRowCount(), 0, "and an empty list");
            searched(store, "");
            Expect.equal(list.getRowCount(), Catalogue.load().size(), "everything again");
        }));

        Harness.test("an add-on that is installed is ticked, in its file's version, and says which checks it adds", () -> at(OWN, home -> {
            Path kept = Files.createDirectories(home.resolve(".osertsuite").resolve("engine-addons"));
            try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(kept.resolve("mine-beta-7.1.zap")))) {
                z.putNextEntry(new ZipEntry("ZapAddOn.xml"));
                z.write(("<zapaddon><ascanrules><ascanrule>a</ascanrule></ascanrules><pscanrules><pscanrule>b</pscanrule>"
                        + "<pscanrule>c</pscanrule></pscanrules></zapaddon>").getBytes(StandardCharsets.UTF_8));
            }
            StorePanel store = Screen.onEdt(StorePanel::new);
            String card = searched(store, "teapots");
            Expect.equal(Screen.first(store, JTable.class).getValueAt(0, 2), true, "ticked");
            Expect.isTrue(card.contains("7.1\n"), "the version that is installed, not the catalogue's");
            Expect.isTrue(card.contains("1 active scan check,") && card.contains("2 passive scan checks,"), "its checks: " + card);
            Expect.isTrue(Screen.button(store, "Reinstall").isEnabled(), "it can be fetched again");
        }));
    }
}
