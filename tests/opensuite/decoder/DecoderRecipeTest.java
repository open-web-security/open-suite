package opensuite.decoder;

import opensuite.core.Bytes;
import opensuite.core.Settings;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
            Expect.isTrue(t.startsWith("opensuite-recipe/1 "), "says what it is: " + t);
        });

        Harness.test("text that is not a recipe, or is half of one, is refused with a reason", () -> {
            for (String bad : new String[] { "", "hello", "opensuite-recipe/2 x", "opensuite-recipe/1 ", "opensuite-recipe/1 name",
                    "opensuite-recipe/1 name decode", "opensuite-recipe/1 name bogus:Base64", "opensuite-recipe/1 name decode:%ZZ",
                    "opensuite-recipe/1 %20 decode:Base64", "opensuite-recipe/1 n decode:Base64\ndecode:URL",
                    "opensuite-recipe/1 n crypto:HMAC?a=1&a=2", "opensuite-recipe/1 n crypto:HMAC?a=" + "x".repeat(Recipe.MOST_VALUE + 1),
                    "opensuite-recipe/1 n " + "decode:Base64 ".repeat(5) + "x".repeat(Recipe.MOST_TEXT) }) {
                try { Recipe.parse(bad); throw new AssertionError("accepted: " + bad); }
                catch (Transforms.Failure e) { Expect.isTrue(!e.getMessage().isEmpty(), "a reason for: " + bad); }
            }
        });

        Harness.test("a recipe with too many steps, or a name too long, is refused", () -> {
            StringBuilder many = new StringBuilder("opensuite-recipe/1 n");
            for (int i = 0; i <= Recipe.MOST_STEPS; i++) many.append(" decode:Base64");
            try { Recipe.parse(many.toString()); throw new AssertionError("accepted"); } catch (Transforms.Failure e) { /* expected */ }
            try { Recipe.parse("opensuite-recipe/1 " + "n".repeat(Recipe.MOST_NAME + 1) + " decode:Base64"); throw new AssertionError("accepted"); }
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
            s.set(RecipeBook.KEY, "garbage\n" + sample().text() + "\nopensuite-recipe/1 x bogus:y");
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

    private static <T> T onEdt(java.util.concurrent.Callable<T> c) {
        try {
            Object[] box = new Object[1];
            javax.swing.SwingUtilities.invokeAndWait(() -> { try { box[0] = c.call(); } catch (Exception e) { throw new RuntimeException(e); } });
            @SuppressWarnings("unchecked") T t = (T) box[0];
            return t;
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
