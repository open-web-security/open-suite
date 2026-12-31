package osertsuite.decoder;

import osertsuite.core.Bytes;
import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;
import java.util.Map;

/** Decoder recipes: the text they are written and shared as, what is kept of a key, the saved list, and running one on new data. */
public final class DecoderRecipeTest {

    private static Recipe.Step step(String kind, String name) { return new Recipe.Step(kind, name, Map.of()); }

    private static Recipe sample() {
        return new Recipe("Peel a cookie", List.of(step(Transforms.DECODE, "URL"), step(Transforms.DECODE, "Base64"), step(Transforms.HASH, "SHA-256")));
    }

    private static Recipe parsed(String text) {
        try { return Recipe.parse(text); } catch (Transforms.Failure e) { throw new RuntimeException("refused: " + e.getMessage(), e); }
    }

    public void run() {
        Harness.suite("Decoder recipes");

        Harness.test("a recipe written as text reads back the same, odd characters included", () -> {
            Recipe r = new Recipe("Ünï = cödé; \"a|b\"\nline", List.of(
                    step(Transforms.DECODE, "Base64"),
                    new Recipe.Step(Transforms.CRYPTO, "HMAC", Map.of("algorithm", "SHA-256", "salt", "a=b&c|d\n%"))));
            Recipe back = parsed(r.text());
            Expect.equal(back, r, "the same recipe");
        });

        Harness.test("a recipe's text is one line a person can read, and can be shared in a message", () -> {
            String t = sample().text();
            Expect.isFalse(t.contains("\n"), "one line");
            Expect.isTrue(t.startsWith("osertsuite-recipe/1 "), "says what it is: " + t);
        });

        Harness.test("text that is not a recipe, or is half of one, is refused with a reason", () -> {
            for (String bad : new String[] { "", "hello", "osertsuite-recipe/2 x", "osertsuite-recipe/1 ", "osertsuite-recipe/1 name",
                    "osertsuite-recipe/1 name decode", "osertsuite-recipe/1 name bogus:Base64", "osertsuite-recipe/1 name decode:%ZZ",
                    "osertsuite-recipe/1 %20 decode:Base64", "osertsuite-recipe/1 n decode:Base64\ndecode:URL",
                    "osertsuite-recipe/1 n crypto:HMAC?a=1&a=2", "osertsuite-recipe/1 n crypto:HMAC?a=" + "x".repeat(Recipe.MOST_VALUE + 1),
                    "osertsuite-recipe/1 n " + "decode:Base64 ".repeat(5) + "x".repeat(Recipe.MOST_TEXT) }) {
                try { Recipe.parse(bad); throw new AssertionError("accepted: " + bad); }
                catch (Transforms.Failure e) { Expect.isTrue(!e.getMessage().isEmpty(), "a reason for: " + bad); }
            }
        });

        Harness.test("a recipe with too many steps, or a name too long, is refused", () -> {
            StringBuilder many = new StringBuilder("osertsuite-recipe/1 n");
            for (int i = 0; i <= Recipe.MOST_STEPS; i++) many.append(" decode:Base64");
            try { Recipe.parse(many.toString()); throw new AssertionError("accepted"); } catch (Transforms.Failure e) { /* expected */ }
            try { Recipe.parse("osertsuite-recipe/1 " + "n".repeat(Recipe.MOST_NAME + 1) + " decode:Base64"); throw new AssertionError("accepted"); }
            catch (Transforms.Failure e) { /* expected */ }
        });

        Harness.test("a recipe with no steps does nothing and says so", () -> {
            DecoderTool tool = onEdt(DecoderTool::new);
            onEdt(() -> { tool.restoreState("abc"); return null; });
            onEdt(() -> null);
            String said = onEdt(() -> { tool.runRecipe(new Recipe("e", List.of())); return tool.recipeProblem(); });
            Expect.isTrue(said.contains("no steps"), said);
        });

        Harness.test("a key is not kept when a recipe is saved, the rest of the settings are", () -> {
            Recipe r = new Recipe("sign", List.of(new Recipe.Step(Transforms.CRYPTO, "HMAC", Map.of("algorithm", "SHA-512", "key", "hunter2", "keyFormat", "ASCII hex"))));
            Recipe kept = r.withoutKeys();
            Map<String, String> v = kept.steps().get(0).values();
            Expect.isFalse(v.containsKey("key"), "no key");
            Expect.equal(v.get("algorithm"), "SHA-512", "algorithm kept");
            Expect.equal(v.get("keyFormat"), "ASCII hex", "format kept");
            Expect.isFalse(kept.text().contains("hunter2"), "not in the text either");
        });

        Harness.test("a hostile settings file with thousands of recipe lines is read as the newest hundred, and each is parsed once", () -> {
            Settings s = new Settings();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 5000; i++) sb.append(new Recipe("r" + i, List.of(new Recipe.Step(Transforms.DECODE, "Base64", Map.of()))).text()).append('\n');
            s.set(RecipeBook.KEY, sb.toString());
            RecipeBook book = new RecipeBook(s);
            Expect.equal(book.names().size(), RecipeBook.MOST, "no more than the most that can be saved");
            Expect.equal(book.names().get(RecipeBook.MOST - 1), "r4999", "the newest are the ones kept");
            Expect.equal(book.recipes().size(), RecipeBook.MOST, "the whole list at once, for the Library");
            book.clear();
        });

        Harness.test("the saved list keeps recipes by name, replaces one of the same name, and removes", () -> {
            RecipeBook book = new RecipeBook(new Settings());
            book.clear();
            book.save(sample());
            book.save(new Recipe("Other", List.of(step(Transforms.ENCODE, "URL"))));
            Expect.equal(book.names(), List.of("Peel a cookie", "Other"), "in the order saved");
            book.save(new Recipe("Peel a cookie", List.of(step(Transforms.DECODE, "HTML"))));
            Expect.equal(book.names().size(), 2, "replaced, not added");
            Expect.equal(book.find("peel a cookie").steps().get(0).name(), "HTML", "the new steps, name matched in any case");
            book.remove("Other");
            Expect.equal(book.names(), List.of("Peel a cookie"), "removed");
            book.clear();
        });

        Harness.test("the saved list outlives the program: a new list over the same settings sees it", () -> {
            Settings s = new Settings();
            RecipeBook a = new RecipeBook(s);
            a.clear();
            a.save(sample());
            Expect.equal(new RecipeBook(s).find("Peel a cookie"), sample(), "read back");
            a.clear();
        });

        Harness.test("a damaged saved list is skipped recipe by recipe, not all lost", () -> {
            Settings s = new Settings();
            s.set(RecipeBook.KEY, "garbage\n" + sample().text() + "\nosertsuite-recipe/1 x bogus:y");
            RecipeBook book = new RecipeBook(s);
            Expect.equal(book.names(), List.of("Peel a cookie"), "the good one survives");
            book.clear();
        });

        Harness.test("the saved list holds a bounded number of recipes", () -> {
            RecipeBook book = new RecipeBook(new Settings());
            book.clear();
            for (int i = 0; i < RecipeBook.MOST + 5; i++) book.save(new Recipe("r" + i, List.of(step(Transforms.DECODE, "Base64"))));
            Expect.equal(book.names().size(), RecipeBook.MOST, "capped; the oldest go first");
            Expect.equal(book.names().get(0), "r5", "oldest dropped");
            book.clear();
        });

        Harness.test("running a recipe on new data gives the same result as doing each step by hand", () -> {
            DecoderTool tool = onEdt(DecoderTool::new);
            String cookie = "aGVsbG8gd29ybGQ%3D";   // "hello world=" encoded: base64 then url
            onEdt(() -> { tool.restoreState(cookie); return null; });
            onEdt(() -> null);
            String result = onEdt(() -> {
                tool.runRecipe(new Recipe("p", List.of(step(Transforms.DECODE, "URL"), step(Transforms.DECODE, "Base64"))));
                return tool.stageText(tool.stageCount() - 1);
            });
            Expect.equal(result, "hello world", "decoded");
            Expect.equal(onEdt(tool::stageCount), 3, "the input, then one pane per step");
        });

        Harness.test("a recipe made from a chain has the steps of the chain, in order", () -> {
            DecoderTool tool = onEdt(DecoderTool::new);
            onEdt(() -> { tool.restoreState("hello"); return null; });
            onEdt(() -> null);
            Recipe r = onEdt(() -> {
                tool.runRecipe(new Recipe("p", List.of(step(Transforms.ENCODE, "Base64"), step(Transforms.ENCODE, "URL"))));
                return tool.recipeOfChain("mine");
            });
            Expect.equal(r.steps().stream().map(Recipe.Step::name).toList(), List.of("base64", "url"), "steps, as the Decoder lists them");
            Expect.equal(r.name(), "mine", "named");
        });

        Harness.test("a recipe step the Decoder does not know stops the run and says which", () -> {
            DecoderTool tool = onEdt(DecoderTool::new);
            onEdt(() -> { tool.restoreState("abc"); return null; });
            onEdt(() -> null);
            String said = onEdt(() -> {
                tool.runRecipe(new Recipe("p", List.of(step(Transforms.DECODE, "Base64"), step(Transforms.DECODE, "Klingon"))));
                return tool.recipeProblem();
            });
            Expect.isTrue(said.contains("Klingon"), "names the step: " + said);
        });

        Harness.test("the Library saves this chain under a new name, renames it, finds it by search, and deletes it", () -> {
            RecipeBook book = new RecipeBook(new Settings());
            book.clear();
            DecoderTool tool = onEdt(DecoderTool::new);
            RecipeLibrary lib = onEdt(tool::library);
            onEdt(() -> { lib.setBook(book); tool.restoreState("aGk="); return null; });
            onEdt(() -> null);
            onEdt(() -> { lib.saveChain(); return null; });
            Expect.isTrue(onEdt(lib::problem).contains("apply an operation first"), "nothing to save before a step");
            onEdt(() -> { tool.runRecipe(new Recipe("p", List.of(step(Transforms.DECODE, "Base64")))); return null; });
            onEdt(() -> { lib.saveChain(); lib.table().removeEditor(); return null; });
            Expect.equal(book.names(), List.of("Recipe 1"), "saved under a free name");
            Expect.isTrue(book.find("Recipe 1").steps().get(0).name().equalsIgnoreCase("Base64"), "with the chain's step");
            Expect.isTrue(onEdt(() -> lib.rename("Recipe 1", "Peel")), "renamed");
            Expect.isFalse(onEdt(() -> lib.rename("Peel", " ")), "a blank name is refused");
            book.save(new Recipe("Other", List.of(step(Transforms.ENCODE, "URL"))));
            onEdt(() -> { lib.refresh(); lib.searchField().setText("pee"); return null; });
            Expect.equal(onEdt(lib::shown), List.of("Peel"), "the search keeps the matching one");
            onEdt(() -> { lib.searchField().setText(""); lib.deleteNow("Other"); return null; });
            Expect.equal(onEdt(lib::shown), List.of("Peel"), "deleted");
            Expect.isTrue(onEdt(() -> String.valueOf(lib.table().getValueAt(0, 2))).equalsIgnoreCase("Base64 decode"), "the steps column");
            book.clear();
        });

        Harness.test("a recipe added as text is listed, not run, until Use is pressed", () -> {
            RecipeBook book = new RecipeBook(new Settings());
            book.clear();
            DecoderTool tool = onEdt(DecoderTool::new);
            RecipeLibrary lib = onEdt(tool::library);
            onEdt(() -> { lib.setBook(book); tool.restoreState("aGk="); return null; });
            onEdt(() -> null);
            onEdt(() -> { lib.add(new Recipe("Shared", List.of(step(Transforms.DECODE, "Base64"))).text()); return null; });
            Expect.equal(book.names(), List.of("Shared"), "listed");
            Expect.equal(onEdt(tool::stageCount), 1, "not run");
            onEdt(() -> { lib.add("not a recipe"); return null; });
            Expect.isTrue(!onEdt(lib::problem).isEmpty(), "bad text is refused with a reason");
            onEdt(() -> { lib.select("Shared"); lib.useSelected(); return null; });
            Expect.equal(onEdt(() -> tool.stageText(tool.stageCount() - 1)), "hi", "Use runs it");
            book.clear();
        });

        Harness.test("the Library pane draws, with Use, its buttons, the two filters and the table; attack templates are greyed", () -> {
            RecipeBook book = new RecipeBook(new Settings());
            book.clear();
            book.save(new Recipe("Peel", List.of(step(Transforms.DECODE, "URL"), step(Transforms.DECODE, "Base64"))));
            DecoderTool tool = onEdt(DecoderTool::new);
            RecipeLibrary lib = onEdt(tool::library);
            java.awt.image.BufferedImage img = onEdt(() -> {
                lib.setBook(book);
                lib.setSize(455, 400);
                layoutAll(lib);
                java.awt.image.BufferedImage i = new java.awt.image.BufferedImage(455, 400, java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = i.createGraphics();
                lib.paint(g);
                g.dispose();
                return i;
            });
            Expect.isTrue(img.getWidth() == 455, "painted without fault");
            Expect.isTrue(onEdt(() -> lib.useButton.isEnabled()) == false, "Use waits for a choice");
            onEdt(() -> { lib.select("Peel"); return null; });
            Expect.isTrue(onEdt(() -> lib.useButton.isEnabled()), "a chosen recipe can be used");
            java.util.List<javax.swing.JToggleButton> chips = onEdt(() -> {
                java.util.List<javax.swing.JToggleButton> out = new java.util.ArrayList<>();
                collect(lib, out);
                return out;
            });
            Expect.equal(chips.size(), 2, "two filters");
            Expect.isTrue(chips.get(0).isSelected() && chips.get(0).getText().equals("Saved recipes"), "saved recipes shown");
            Expect.isTrue(!chips.get(1).isEnabled() && chips.get(1).getToolTipText().contains("OT-DECODER-ATTACK-TEMPLATES"), "attack templates greyed with its code");
            book.clear();
        });

        Harness.test("a crypto step without its key waits for the key, and a step with one runs", () -> {
            Map<String, String> v = Map.of("algorithm", "SHA-256", "key", "k", "keyFormat", CryptoOps.TEXT);
            Recipe r = new Recipe("mac", List.of(new Recipe.Step(Transforms.CRYPTO, "HMAC", v)));
            Expect.isTrue(Recipe.needsKey(r.withoutKeys().steps().get(0)), "the stored step needs a key");
            Expect.isFalse(Recipe.needsKey(r.steps().get(0)), "a step with its key does not");
            Expect.isFalse(Recipe.needsKey(step(Transforms.DECODE, "URL")), "a plain step never does");
            DecoderTool tool = onEdt(DecoderTool::new);
            onEdt(() -> { tool.restoreState("data"); return null; });
            onEdt(() -> null);
            String out = onEdt(() -> { tool.runRecipe(r); return tool.stageText(tool.stageCount() - 1); });
            Expect.equal(out.replace(" ", "").length(), 64, "an HMAC-SHA-256 in hex: " + out);
            Expect.equal(Bytes.str(new byte[0]), "", "sanity");
        });
    }

    private static void layoutAll(java.awt.Container c) {
        c.doLayout();
        for (java.awt.Component k : c.getComponents()) if (k instanceof java.awt.Container cc) layoutAll(cc);
    }

    private static void collect(java.awt.Container c, java.util.List<javax.swing.JToggleButton> out) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof javax.swing.JToggleButton t) out.add(t);
            else if (k instanceof java.awt.Container cc) collect(cc, out);
        }
    }

    private static <T> T onEdt(java.util.concurrent.Callable<T> c) {
        try {
            Object[] box = new Object[1];
            javax.swing.SwingUtilities.invokeAndWait(() -> { try { box[0] = c.call(); } catch (Exception e) { throw new RuntimeException(e); } });
            @SuppressWarnings("unchecked") T t = (T) box[0];
            return t;
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
