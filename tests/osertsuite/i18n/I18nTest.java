package osertsuite.i18n;

import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.Theme;

import java.util.Locale;
import osertsuite.ui.SettingsDialog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Tests for {@link I18n} bundle loading, fallback, template formatting, precedence, persistence and CJK font selection. */
public final class I18nTest {

    public void run() {
        Harness.suite("i18n");

        Harness.test("UTF-8 bundle lookup translates present keys and falls back to English when missing or blank", () -> {
            try {
                I18n.load("osertsuite.i18n.test_messages", Locale.SIMPLIFIED_CHINESE, I18nTest.class.getClassLoader());
                Expect.equal(I18n.locale(), Locale.SIMPLIFIED_CHINESE, "active locale is zh_CN");
                Expect.equal(I18n.t("Settings"), "设置", "UTF-8 Chinese value loaded");
                Expect.equal(I18n.t("Exit"), "退出", "second key loaded");
                Expect.equal(I18n.t("Untranslated string"), "Untranslated string", "missing key falls back to English");
                Expect.equal(I18n.t("BlankKey"), "BlankKey", "blank translation falls back to English");
                Expect.isTrue(I18n.t(null) == null, "null key returns null");
            } finally {
                I18n.init();
            }
        });

        Harness.test("English locale never falls back to a Chinese JVM default locale", () -> {
            Locale original = Locale.getDefault();
            try {
                Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
                I18n.load("osertsuite.i18n.test_messages", Locale.ENGLISH, I18nTest.class.getClassLoader());
                Expect.equal(I18n.locale(), Locale.ENGLISH, "active locale is English");
                Expect.equal(I18n.t("Settings"), "Settings", "English stays English even when JVM default is zh_CN");
                Expect.isFalse(I18n.isCjk(), "English is not CJK");
            } finally {
                Locale.setDefault(original);
                I18n.init();
            }
        });

        Harness.test("template formatting handles reordering, repetition, apostrophes and malformed braces safely", () -> {
            try {
                I18n.load("osertsuite.i18n.test_messages", Locale.SIMPLIFIED_CHINESE, I18nTest.class.getClassLoader());
                Expect.equal(I18n.t("Don't save {0}", "work.osertsuite"), "不要保存 work.osertsuite",
                        "apostrophe preserved in translated key");
                Expect.equal(I18n.t("{0} in {1}", "Proxy", "Settings"), "Settings 中的 Proxy",
                        "translators can reorder arguments");
                Expect.equal(I18n.t("Repeated {0} and {0}", 42), "重复 42 与 42",
                        "same argument referenced twice");
                Expect.equal(I18n.t("Can't open {0}: {1}", "file", "denied"), "Can't open file: denied",
                        "fallback English key preserves apostrophes");
                Expect.equal(I18n.format("Keep {2} and {bad} and {0", "x"), "Keep {2} and {bad} and {0",
                        "out-of-range and malformed braces are left untouched");
            } finally {
                I18n.init();
            }
        });

        Harness.test("locale precedence: system property > env var > user setting > system locale", () -> {
            Expect.equal(I18n.resolveLocale("zh_CN", "en", "en", Locale.US), Locale.SIMPLIFIED_CHINESE,
                    "system property overrides env, setting and system");
            Expect.equal(I18n.resolveLocale("", "zh-CN", "en", Locale.US), Locale.SIMPLIFIED_CHINESE,
                    "env var overrides setting and system when property is blank");
            Expect.equal(I18n.resolveLocale(null, null, "zh_CN", Locale.US), Locale.SIMPLIFIED_CHINESE,
                    "user setting overrides system when property and env are absent");
            Expect.equal(I18n.resolveLocale(null, null, "en", Locale.SIMPLIFIED_CHINESE), Locale.ENGLISH,
                    "user setting can override Chinese system locale back to English");
            Expect.equal(I18n.resolveLocale(null, null, "system", Locale.SIMPLIFIED_CHINESE), Locale.SIMPLIFIED_CHINESE,
                    "system setting follows Chinese system locale");
            Expect.equal(I18n.resolveLocale("system", "zh_CN", "zh_CN", Locale.US), Locale.ENGLISH,
                    "explicit -Dosertsuite.lang=system follows system locale over env and user setting");
            Expect.equal(I18n.resolveLocale(null, "zh", null, Locale.US), Locale.SIMPLIFIED_CHINESE,
                    "bare zh normalizes to zh_CN");
            Expect.equal(I18n.resolveLocale(null, "zh-Hans-CN", null, Locale.US), Locale.SIMPLIFIED_CHINESE,
                    "zh-Hans-CN normalizes to zh_CN");
        });

        Harness.test("language preference persists through Settings and Preferences", () -> {
            Settings s = new Settings();
            try {
                I18n.saveSetting(s, I18n.SIMPLIFIED_CHINESE);
                Expect.equal(s.get(I18n.SETTING_KEY, ""), I18n.SIMPLIFIED_CHINESE, "saved to Settings");
                Expect.equal(I18n.savedSetting(), I18n.SIMPLIFIED_CHINESE, "saved to Preferences");

                I18n.saveSetting(s, I18n.ENGLISH);
                Expect.equal(s.get(I18n.SETTING_KEY, ""), I18n.ENGLISH, "updated to en in Settings");
                Expect.equal(I18n.savedSetting(), I18n.ENGLISH, "updated to en in Preferences");

                I18n.saveSetting(s, I18n.SYSTEM);
                Expect.equal(s.get(I18n.SETTING_KEY, I18n.SYSTEM), I18n.SYSTEM, "reset to system in Settings");
                Expect.equal(I18n.savedSetting(), I18n.SYSTEM, "reset to system in Preferences");
            } finally {
                I18n.saveSetting(s, I18n.SYSTEM);
            }
        });

        Harness.test("CJK font selection keeps Dialog in English mode and selects CJK-capable font when active", () -> {
            Expect.equal(Theme.chooseUiFontFamily(false, new String[]{"Noto Sans CJK SC", "Microsoft YaHei"}), "Dialog",
                    "English mode always keeps Dialog");
            Expect.equal(Theme.chooseUiFontFamily(true, new String[]{"Arial", "Helvetica"}), "Dialog",
                    "falls back to Dialog when no preferred CJK font is available");
            String picked = Theme.chooseUiFontFamily(true, new String[]{"Arial", "Noto Sans CJK SC"});
            Expect.isTrue("Noto Sans CJK SC".equals(picked) || "Dialog".equals(picked),
                    "picks preferred CJK font when installed and capable, otherwise Dialog");
        });

        Harness.test("settings search matches both English and translated labels", () -> {
            try {
                I18n.load("osertsuite.i18n.messages", Locale.SIMPLIFIED_CHINESE, I18nTest.class.getClassLoader());
                Expect.isTrue(SettingsDialog.matchesSearch("User interface", "Display", "display"),
                        "English page name matches");
                Expect.isTrue(SettingsDialog.matchesSearch("User interface", "Display", "user interface"),
                        "English section name matches");
                Expect.isTrue(SettingsDialog.matchesSearch("User interface", "Display", "显示"),
                        "Chinese page name matches");
                Expect.isTrue(SettingsDialog.matchesSearch("User interface", "Display", "用户界面"),
                        "Chinese section name matches");
                Expect.isFalse(SettingsDialog.matchesSearch("User interface", "Display", "proxy"),
                        "unrelated query does not match");
                Expect.isTrue(SettingsDialog.matchesSearch("Tools", "Proxy", "工具"),
                        "Chinese section matches");
                Expect.isTrue(SettingsDialog.matchesSearch("Tools", "Proxy", "proxy"),
                        "a tool's page is found by its English name");
                Expect.equal(osertsuite.ui.theme.FlatTabbedPaneUI.displayTitle("proxy"), "Proxy",
                        "a tool's name stays in English");
                Expect.equal(osertsuite.ui.theme.FlatTabbedPaneUI.displayTitle("collaborator (3) \u2022"), "Collaborator (3) \u2022",
                        "top tab keeps the tool name, unread count and dot");
                Expect.equal(osertsuite.ui.theme.FlatTabbedPaneUI.displayTitle("Pretty"), "美化",
                        "message editor view tab translates");
            } finally {
                I18n.init();
            }
        });

        Harness.test("zh_CN translates core UI chrome, tooltips, menus, inspector headings and error templates", () -> {
            try {
                I18n.load(I18n.BASE_NAME, Locale.SIMPLIFIED_CHINESE, I18n.class.getClassLoader());
                String[] sampleKeys = {
                    "Scroll the tabs left", "Scroll the tabs right", "OSERT Suite documentation",
                    "Support Center", "Release notes", "Hide tab", "Task actions",
                    "Request attributes", "Request headers", "Response headers",
                    "Audit checks - passive", "Proxy (all traffic)", "Logger view filter",
                    "Side by side", "Stacked", "Dock on the right"
                };
                for (String k : sampleKeys) {
                    String v = I18n.t(k);
                    Expect.isTrue(!v.equals(k), "zh_CN translates '" + k + "'");
                }
                Expect.equal(I18n.t("{0} events", 3), "3 条事件", "status bar event count template");
                Expect.equal(I18n.t("{0} issues", 2), "2 个问题", "status bar issue count template");
                Expect.equal(I18n.t("Issues ({0})", 5), "问题（5）", "issues tab count template");
                Expect.equal(I18n.t("Could not save: {0}", "disk full"), "无法保存：disk full", "error dialog template");
                // Send-to context menu templates keep tool names in English
                Expect.equal(I18n.t("Send to {0}", "Repeater"), "发送到 Repeater", "send-to template");
                Expect.equal(I18n.t("Send to {0} (request)", "Comparer"), "发送到 Comparer（请求）", "send-to request template");
                Expect.equal(I18n.t("Send to {0} (response)", "Comparer"), "发送到 Comparer（响应）", "send-to response template");
                for (String tool : new String[]{"Dashboard", "Target", "Proxy", "Intruder", "Repeater", "Collaborator",
                        "Sequencer", "Decoder", "Comparer", "Logger", "Organizer", "Agents", "Locator", "Extensions", "Discover"}) {
                    Expect.equal(I18n.t(tool), tool, "tool tab name stays English: " + tool);
                }
                Expect.equal(I18n.t("Crawl"), "爬虫", "crawl term uses 爬虫");
                Expect.equal(I18n.t("First"), "首次", "First translates as 首次");
                // Multi-select Proxy history context menu & alerts & highlight colours
                Expect.equal(I18n.t("Add selection to scope"), "将所选项添加到作用域", "multi-select add to scope");
                Expect.equal(I18n.t("Delete selected items"), "删除所选条目", "multi-select delete");
                Expect.equal(I18n.t("Copy selected URLs"), "复制所选 URL", "multi-select copy URLs");
                Expect.equal(I18n.t("Save selected items"), "保存所选条目", "multi-select save");
                Expect.equal(I18n.t("Red"), "红色", "highlight colour Red");
                Expect.equal(I18n.t("Copy URLs in this host"), "复制此主机下的 URL", "target site map copy host URLs");
            } finally {
                I18n.init();
            }
        });

        Harness.test("zh_CN translates Intruder payload types at display and keeps their original values", () -> {
            try {
                I18n.load(I18n.BASE_NAME, Locale.SIMPLIFIED_CHINESE, I18n.class.getClassLoader());
                Expect.equal(I18n.t("Simple list"), "简单列表", "simple list payload type");
                Expect.equal(I18n.t("Brute forcer"), "暴力破解", "brute forcer payload type");

                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    try {
                        osertsuite.intruder.PayloadSet set = new osertsuite.intruder.PayloadSet();
                        var comboField = set.getClass().getDeclaredField("typeCombo");
                        comboField.setAccessible(true);
                        @SuppressWarnings("unchecked")
                        javax.swing.JComboBox<Object> combo = (javax.swing.JComboBox<Object>) comboField.get(set);
                        var generatorsField = set.getClass().getDeclaredField("generators");
                        generatorsField.setAccessible(true);
                        osertsuite.intruder.PayloadGenerator[] generators = (osertsuite.intruder.PayloadGenerator[]) generatorsField.get(set);

                        Expect.equal(combo.getItemAt(0), "simple list", "payload type model keeps its original value");
                        javax.swing.JList<Object> list = new javax.swing.JList<>();
                        for (int i = 0; i < combo.getItemCount(); i++) {
                            Object item = combo.getItemAt(i);
                            String original = osertsuite.ui.Ui.sentence(String.valueOf(item));
                            java.awt.Component rendered = combo.getRenderer().getListCellRendererComponent(list, item, i, false, false);
                            String shown = ((javax.swing.JLabel) rendered).getText();
                            Expect.equal(shown, I18n.t(original), "rendered payload type " + original);
                            Expect.isTrue(!shown.equals(original), "zh_CN renders payload type '" + original + "'");
                            String description = generators[i].description();
                            Expect.isTrue(!I18n.t(description).equals(description), "zh_CN describes payload type '" + original + "'");
                        }
                        java.awt.Component first = combo.getRenderer().getListCellRendererComponent(list, combo.getItemAt(0), -1, false, false);
                        Expect.equal(((javax.swing.JLabel) first).getText(), "简单列表", "selected payload type is translated");

                        I18n.load(I18n.BASE_NAME, Locale.ENGLISH, I18n.class.getClassLoader());
                        java.awt.Component english = combo.getRenderer().getListCellRendererComponent(list, combo.getItemAt(0), -1, false, false);
                        Expect.equal(((javax.swing.JLabel) english).getText(), "Simple list", "English payload type is unchanged");
                    } catch (ReflectiveOperationException e) {
                        throw new RuntimeException(e);
                    }
                });
            } catch (InterruptedException | java.lang.reflect.InvocationTargetException e) {
                throw new RuntimeException(e);
            } finally {
                I18n.init();
            }
        });

        Harness.test("zh_CN catalogue is valid, has matching placeholders, no duplicates or orphans, and covers all static I18n.t literals", () -> {
            try {
            Path propsPath = Path.of("src/osertsuite/i18n/messages_zh_CN.properties");
            Expect.isTrue(Files.isRegularFile(propsPath), "messages_zh_CN.properties exists");

            // 1. Check for duplicate keys in raw file and load via Properties (UTF-8)
            List<String> rawLines = Files.readAllLines(propsPath, StandardCharsets.UTF_8);
            Set<String> seenRawKeys = new HashSet<>();
            List<String> duplicates = new ArrayList<>();
            for (String line : rawLines) {
                String trimmed = line.stripLeading();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
                String rawKey = extractRawKey(trimmed);
                if (!seenRawKeys.add(rawKey)) duplicates.add(rawKey);
            }
            Expect.equal(String.join(", ", duplicates), "", "no duplicate keys in messages_zh_CN.properties");

            Properties props = new Properties();
            try (var reader = Files.newBufferedReader(propsPath, StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            Expect.isTrue(props.size() > 1000, "zh_CN catalogue has comprehensive entries: " + props.size());

            // 2. Check no empty values & placeholder parity, and verify ResourceBundle lookup matches
            List<String> emptyValues = new ArrayList<>();
            List<String> badPlaceholders = new ArrayList<>();
            Pattern placeholder = Pattern.compile("\\{(\\d+)\\}");
            try {
                I18n.load("osertsuite.i18n.messages", Locale.SIMPLIFIED_CHINESE, I18nTest.class.getClassLoader());
                for (String key : props.stringPropertyNames()) {
                    String val = props.getProperty(key);
                    if (val == null || val.isBlank()) {
                        emptyValues.add(key);
                        continue;
                    }
                    Expect.equal(I18n.t(key), val, "ResourceBundle resolves key: " + key);
                    Set<String> kPh = placeholdersOf(placeholder, key);
                    Set<String> vPh = placeholdersOf(placeholder, val);
                    if (!kPh.equals(vPh)) {
                        badPlaceholders.add(key + " (key=" + kPh + ", val=" + vPh + ")");
                    }
                }
            } finally {
                I18n.init();
            }
            Expect.equal(String.join(", ", emptyValues), "", "no empty translations");
            Expect.equal(String.join("; ", badPlaceholders), "", "placeholders match between key and translation");

            // 3. Collect all static I18n.t("...") literals in src/ + SettingsDialog page/section labels
            Set<String> usedKeys = collectStaticI18nKeys(Path.of("src"));
            Set<String> sourceLiterals = collectSourceLiterals(Path.of("src"));
            Set<String> dynamicSettingsKeys = collectSettingsDialogLabels(Path.of("src/osertsuite/ui/SettingsDialog.java"));

            List<String> missing = new ArrayList<>();
            for (String used : usedKeys) {
                if (!props.containsKey(used)) missing.add(used);
            }
            Expect.equal(String.join(" | ", missing), "", "every static I18n.t literal has a zh_CN translation");

            Set<String> dynamicViewTabs = Set.of("Pretty", "Raw", "Render");
            Set<String> dynamicToolNames = Set.of(
                    "Dashboard", "Target", "Proxy", "Intruder", "Repeater", "Collaborator",
                    "Sequencer", "Decoder", "Comparer", "Logger", "Organizer", "Scanner",
                    "Extensions", "Agents", "Locator", "Discover");
            // Keys built at run time: enum names shown by combo boxes, column names followed by
            // a colon, and the session authentication messages.
            Set<String> dynamicBuiltKeys = new HashSet<>(Set.of(
                    "Time:", "Repeat:",
                    "Enter the password to send.", "Enter the token to send.", "Enter the key to send.",
                    "Enter the name of the header that carries the key.",
                    "Enter the name of the parameter that carries the key."));
            for (Enum<?> e : osertsuite.session.SessionRule.Trigger.values()) dynamicBuiltKeys.add(e.name());
            for (Enum<?> e : osertsuite.session.Extraction.From.values()) dynamicBuiltKeys.add(e.name());
            // Payload type names are stored with a leading space and displayed trimmed.
            try {
                var set = new osertsuite.intruder.PayloadSet();
                var field = set.getClass().getDeclaredField("generators");
                field.setAccessible(true);
                for (var generator : (osertsuite.intruder.PayloadGenerator[]) field.get(set))
                    dynamicBuiltKeys.add(osertsuite.ui.Ui.sentence(generator.label().trim()));
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e);
            }

            List<String> orphans = new ArrayList<>();
            for (String key : props.stringPropertyNames()) {
                // Keys translated when drawn rather than at an I18n.t("...") literal: table column
                // titles, section titles, segmented buttons and similar helpers.
                if (!usedKeys.contains(key) && !dynamicSettingsKeys.contains(key) && !dynamicBuiltKeys.contains(key)
                        && !dynamicViewTabs.contains(key) && !dynamicToolNames.contains(key)
                        && !sourceLiterals.contains(key) && !sourceLiterals.contains(lowerFirst(key))) orphans.add(key);
            }
            Expect.equal(String.join(" | ", orphans), "", "every zh_CN key is used in src");
            } catch (IOException e) { throw new RuntimeException(e); }
        });
    }

    private static String extractRawKey(String line) {
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (esc) {
                sb.append('\\').append(c);
                esc = false;
            } else if (c == '\\') {
                esc = true;
            } else if (c == '=' || c == ':' || c == ' ' || c == '\t') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Set<String> placeholdersOf(Pattern p, String s) {
        Set<String> out = new HashSet<>();
        Matcher m = p.matcher(s);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** Every string literal in src, so keys translated at draw time still count as used. */
    private static Set<String> collectSourceLiterals(Path srcRoot) throws IOException {
        Set<String> out = new HashSet<>();
        try (Stream<Path> walk = Files.walk(srcRoot)) {
            for (Path f : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(f, StandardCharsets.UTF_8);
                int n = src.length(), i = 0;
                while (i < n) {
                    char c = src.charAt(i);
                    if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                        int nl = src.indexOf('\n', i);
                        i = nl < 0 ? n : nl + 1;
                    } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                        int end = src.indexOf("*/", i + 2);
                        i = end < 0 ? n : end + 2;
                    } else if (src.startsWith("\"\"\"", i)) {
                        int end = src.indexOf("\"\"\"", i + 3);
                        i = end < 0 ? n : end + 3;
                    } else if (c == '\'') {
                        i = skipChar(src, i);
                    } else if (c == '"') {
                        StringBuilder sb = new StringBuilder();
                        i = readString(src, i, sb);
                        out.add(sb.toString());
                    } else {
                        i++;
                    }
                }
            }
        }
        return out;
    }

    private static String lowerFirst(String s) {
        return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    private static Set<String> collectSettingsDialogLabels(Path file) throws IOException {
        Set<String> out = new HashSet<>();
        String src = Files.readString(file, StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("new\\s+Page\\((null|\"[^\"]+\"),\\s*\"([^\"]+)\"").matcher(src);
        while (m.find()) {
            String sec = m.group(1);
            if (!"null".equals(sec)) out.add(sec.substring(1, sec.length() - 1));
            out.add(m.group(2));
        }
        return out;
    }

    private static Set<String> collectStaticI18nKeys(Path srcRoot) throws IOException {
        Set<String> keys = new HashSet<>();
        try (Stream<Path> walk = Files.walk(srcRoot)) {
            List<Path> files = walk.filter(p -> p.toString().endsWith(".java")).toList();
            for (Path f : files) {
                String src = Files.readString(f, StandardCharsets.UTF_8);
                if (!src.contains("I18n.t(")) continue;
                extractI18nLiterals(src, keys);
            }
        }
        return keys;
    }

    private static void extractI18nLiterals(String src, Set<String> out) {
        int n = src.length();
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                int nl = src.indexOf('\n', i);
                i = nl < 0 ? n : nl + 1;
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                int end = src.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            } else if (c == '"') {
                i = skipString(src, i);
            } else if (c == '\'') {
                i = skipChar(src, i);
            } else if (src.startsWith("I18n.t(", i) && (i == 0 || !Character.isJavaIdentifierPart(src.charAt(i - 1)))) {
                int pos = skipWs(src, i + 7);
                if (pos < n && src.charAt(pos) == '"') {
                    StringBuilder sb = new StringBuilder();
                    boolean pure = true;
                    while (true) {
                        int next = readString(src, pos, sb);
                        pos = skipWs(src, next);
                        if (pos < n && src.charAt(pos) == '+') {
                            pos = skipWs(src, pos + 1);
                            if (pos < n && src.charAt(pos) == '"') continue;
                            pure = false;
                            break;
                        }
                        if (pos < n && (src.charAt(pos) == ')' || src.charAt(pos) == ',')) break;
                        pure = false;
                        break;
                    }
                    if (pure) out.add(sb.toString());
                    i = pos;
                } else {
                    i += 7;
                }
            } else {
                i++;
            }
        }
    }

    private static int skipWs(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static int skipString(String s, int i) {
        i++;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '\\') i++;
            else if (c == '"') break;
        }
        return i;
    }

    private static int skipChar(String s, int i) {
        i++;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '\\') i++;
            else if (c == '\'') break;
        }
        return i;
    }

    private static int readString(String s, int i, StringBuilder out) {
        i++; // skip opening "
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') break;
            if (c == '\\' && i < s.length()) {
                char esc = s.charAt(i++);
                switch (esc) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '\'' -> out.append('\'');
                    case 'u' -> {
                        if (i + 4 <= s.length()) {
                            out.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                    }
                    default -> out.append(esc);
                }
            } else {
                out.append(c);
            }
        }
        return i;
    }
}
