package osertsuite.decoder;

import osertsuite.core.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The recipes a person has saved, kept in the settings one line each, in the order they were saved. Names are matched without regard to
 * case. At most {@link #MOST} are kept; saving one more drops the oldest. A line that cannot be read is skipped, not the others.
 */
final class RecipeBook {
    static final String KEY = "decoder.recipes";
    static final int MOST = 100;

    private final Settings settings;

    RecipeBook(Settings settings) { this.settings = settings; }

    synchronized List<String> names() {
        List<String> out = new ArrayList<>();
        for (Recipe r : all()) out.add(r.name());
        return out;
    }

    synchronized Recipe find(String name) {
        for (Recipe r : all()) if (same(r.name(), name)) return r;
        return null;
    }

    /** Keep this recipe, without its keys, in place of one of the same name. */
    synchronized void save(Recipe recipe) {
        if (recipe.name().isBlank() || recipe.name().length() > Recipe.MOST_NAME) throw new IllegalArgumentException("a recipe needs a name of 1 to " + Recipe.MOST_NAME + " characters");
        if (recipe.steps().isEmpty() || recipe.steps().size() > Recipe.MOST_STEPS) throw new IllegalArgumentException("a recipe needs 1 to " + Recipe.MOST_STEPS + " steps");
        List<Recipe> list = all();
        list.removeIf(r -> same(r.name(), recipe.name()));
        list.add(recipe.withoutKeys());
        while (list.size() > MOST) list.remove(0);
        write(list);
    }

    /** Give a recipe a new name, in its place in the list. */
    synchronized void rename(String from, String to) {
        List<Recipe> list = all();
        for (int i = 0; i < list.size(); i++) {
            if (same(list.get(i).name(), from)) { list.set(i, new Recipe(to, list.get(i).steps())); write(list); return; }
        }
    }

    synchronized void remove(String name) {
        List<Recipe> list = all();
        if (list.removeIf(r -> same(r.name(), name))) write(list);
    }

    synchronized void clear() { settings.remove(KEY); }

    /** Every saved recipe, read once, for a view that shows them all. */
    synchronized List<Recipe> recipes() { return all(); }

    /**
     * The newest {@link #MOST} recipes the settings hold. A settings file from elsewhere may hold far more lines than can ever be
     * saved, so reading stops once that many are read, newest first.
     */
    private List<Recipe> all() {
        List<Recipe> out = new ArrayList<>();
        String[] lines = settings.get(KEY, "").split("\n");
        for (int i = lines.length - 1; i >= 0 && out.size() < MOST; i--) {
            if (lines[i].isBlank()) continue;
            try { out.add(0, Recipe.parse(lines[i])); } catch (Transforms.Failure skipped) { /* one damaged line is not all lost */ }
        }
        return out;
    }

    private void write(List<Recipe> list) {
        StringBuilder sb = new StringBuilder();
        for (Recipe r : list) sb.append(r.text()).append('\n');
        settings.set(KEY, sb.toString());
    }

    private static boolean same(String a, String b) { return a.toLowerCase(Locale.ROOT).equals(String.valueOf(b).toLowerCase(Locale.ROOT)); }
}
