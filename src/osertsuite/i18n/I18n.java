package osertsuite.i18n;

import osertsuite.core.Settings;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import java.util.prefs.Preferences;

/**
 * Internationalisation lookup backed by UTF-8 Java {@code .properties} resource bundles.
 *
 * <p>The English UI text is the lookup key; any missing entry falls back to the English key
 * unchanged. Settings keys, tool names, project data and log output stay in English and must
 * not pass through this class.
 *
 * <p>Locale precedence at startup:
 * <ol>
 *   <li>System property {@code -Dosertsuite.lang=}</li>
 *   <li>Environment variable {@code OSERTSUITE_LANG}</li>
 *   <li>Saved user preference {@code ui.language}</li>
 *   <li>System {@link Locale#getDefault()}</li>
 * </ol>
 *
 * <p>Template placeholders use indexed braces ({@code {0}}, {@code {1}}, ...) so translators
 * can reorder arguments freely. Unlike {@link java.text.MessageFormat}, single quotes
 * ({@code '}) are always literal and never need doubling, which avoids mangling English keys
 * containing contractions.
 */
public final class I18n {

    public static final String BASE_NAME = "osertsuite.i18n.messages";
    public static final String SETTING_KEY = "ui.language";
    public static final String PROP_KEY = "osertsuite.lang";
    public static final String ENV_KEY = "OSERTSUITE_LANG";

    public static final String SYSTEM = "system";
    public static final String ENGLISH = "en";
    public static final String SIMPLIFIED_CHINESE = "zh_CN";

    private static final String PREFS_NODE = "osertsuite.v1";

    private static volatile Locale activeLocale = Locale.ENGLISH;
    private static volatile ResourceBundle activeBundle;

    private I18n() {}

    /** Initialize (or re-initialize) the active locale and bundle from properties, env, prefs and system locale. */
    public static void init() {
        Locale resolved = resolveLocale(
                System.getProperty(PROP_KEY),
                System.getenv(ENV_KEY),
                savedSetting(),
                Locale.getDefault());
        load(BASE_NAME, resolved, I18n.class.getClassLoader());
    }

    /** Translate {@code key} for the active locale, falling back to {@code key} when missing. */
    public static String t(String key) {
        if (key == null) return null;
        ResourceBundle b = activeBundle;
        if (b != null && b.containsKey(key)) {
            String value = b.getString(key);
            if (!value.isEmpty()) return value;
        }
        return key;
    }

    /**
     * Translate {@code key} and substitute {@code {0}}, {@code {1}}, ... placeholders with {@code args}.
     * Apostrophes are treated literally; out-of-range or malformed braces are left untouched.
     */
    public static String t(String key, Object... args) {
        String template = t(key);
        if (template == null || args == null || args.length == 0) return template;
        return format(template, args);
    }

    /** Format indexed placeholders {@code {0}}, {@code {1}}, ... without {@code MessageFormat} apostrophe quirks. */
    public static String format(String template, Object... args) {
        if (template == null || args == null || args.length == 0) return template;
        int len = template.length();
        StringBuilder out = null;
        int i = 0;
        while (i < len) {
            char c = template.charAt(i);
            if (c == '{') {
                int j = i + 1;
                while (j < len && template.charAt(j) >= '0' && template.charAt(j) <= '9') j++;
                if (j > i + 1 && j < len && template.charAt(j) == '}') {
                    int idx = parseNonNegativeInt(template, i + 1, j);
                    if (idx >= 0 && idx < args.length) {
                        if (out == null) {
                            out = new StringBuilder(len + 16);
                            out.append(template, 0, i);
                        }
                        out.append(args[idx]);
                        i = j + 1;
                        continue;
                    }
                }
            }
            if (out != null) out.append(c);
            i++;
        }
        return out == null ? template : out.toString();
    }

    private static int parseNonNegativeInt(String s, int start, int end) {
        if (end - start > 9) return -1;
        int n = 0;
        for (int i = start; i < end; i++) n = n * 10 + (s.charAt(i) - '0');
        return n;
    }

    /** The active locale. */
    public static Locale locale() { return activeLocale; }

    /** Whether the active locale uses CJK characters (Chinese, Japanese or Korean). */
    public static boolean isCjk() { return isCjk(activeLocale); }

    /** Whether {@code locale} uses CJK characters. */
    public static boolean isCjk(Locale locale) {
        if (locale == null) return false;
        String lang = locale.getLanguage();
        return "zh".equals(lang) || "ja".equals(lang) || "ko".equals(lang);
    }

    /**
     * Resolve the effective locale according to precedence:
     * {@code -Dosertsuite.lang=} &gt; {@code OSERTSUITE_LANG} &gt; user setting &gt; system locale.
     */
    public static Locale resolveLocale(String sysProp, String envVar, String userSetting, Locale systemLocale) {
        Locale fallback = normalize(systemLocale == null ? Locale.ENGLISH : systemLocale);
        String chosen = firstNonBlank(sysProp, envVar, userSetting);
        if (chosen == null || chosen.equalsIgnoreCase(SYSTEM)) return fallback;
        Locale parsed = parseLocale(chosen);
        return parsed != null ? parsed : fallback;
    }

    /** Parse a language tag such as {@code en}, {@code zh_CN}, {@code zh-CN}, {@code zh}, or {@code system}. */
    public static Locale parseLocale(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        if (s.isEmpty() || s.equalsIgnoreCase(SYSTEM)) return null;
        String tag = s.replace('_', '-');
        Locale loc = Locale.forLanguageTag(tag);
        if (loc.getLanguage().isEmpty()) return null;
        return normalize(loc);
    }

    /** Normalize a locale so Simplified Chinese variants resolve to {@code zh_CN} and English to {@code en}. */
    static Locale normalize(Locale loc) {
        if (loc == null) return Locale.ENGLISH;
        String lang = loc.getLanguage();
        if (lang == null || lang.isEmpty() || "en".equalsIgnoreCase(lang)) return Locale.ENGLISH;
        if ("zh".equalsIgnoreCase(lang)) {
            String country = loc.getCountry();
            String script = loc.getScript();
            if ("Hans".equalsIgnoreCase(script)
                    || country.isEmpty()
                    || "CN".equalsIgnoreCase(country)
                    || "SG".equalsIgnoreCase(country)) {
                return Locale.SIMPLIFIED_CHINESE;
            }
            if ("Hant".equalsIgnoreCase(script) && country.isEmpty()) {
                return Locale.TRADITIONAL_CHINESE;
            }
            return Locale.of("zh", country.toUpperCase(Locale.ROOT));
        }
        return loc;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.strip();
        }
        return null;
    }

    /** The saved language preference ({@code "system"}, {@code "en"}, {@code "zh_CN"}, ...). */
    public static String savedSetting() {
        try {
            String v = Preferences.userRoot().node(PREFS_NODE).get(SETTING_KEY, SYSTEM);
            return (v == null || v.isBlank()) ? SYSTEM : v.strip();
        } catch (Exception e) {
            return SYSTEM;
        }
    }

    /** Persist the language preference to both {@link Settings} and {@link Preferences}. */
    public static void saveSetting(Settings settings, String code) {
        boolean isSystem = code == null || code.isBlank() || SYSTEM.equalsIgnoreCase(code.strip());
        String clean = isSystem ? null : code.strip();
        if (settings != null) {
            if (clean == null) settings.remove(SETTING_KEY);
            else settings.set(SETTING_KEY, clean);
        }
        try {
            Preferences node = Preferences.userRoot().node(PREFS_NODE);
            if (clean == null) node.remove(SETTING_KEY);
            else node.put(SETTING_KEY, clean);
            node.flush();
        } catch (Exception ignore) { }
    }

    /** Name of the active external override ({@code "-Dosertsuite.lang"} or {@code "OSERTSUITE_LANG"}), or null if none. */
    public static String activeOverrideSource() {
        String p = System.getProperty(PROP_KEY);
        if (p != null && !p.isBlank()) return "-D" + PROP_KEY + "=" + p.strip();
        String e = System.getenv(ENV_KEY);
        if (e != null && !e.isBlank()) return ENV_KEY + "=" + e.strip();
        return null;
    }

    /** Load a specific resource bundle for {@code locale}; package-visible for testing. */
    static void load(String baseName, Locale locale, ClassLoader loader) {
        Locale normalized = normalize(locale);
        activeLocale = normalized;
        if ("en".equals(normalized.getLanguage())) {
            activeBundle = null;
            return;
        }
        try {
            ResourceBundle.clearCache(loader);
            activeBundle = ResourceBundle.getBundle(baseName, normalized, loader, UTF8_NO_FALLBACK);
        } catch (MissingResourceException e) {
            activeBundle = null;
        }
    }

    /** Direct bundle injection for unit tests. */
    static void useBundle(Locale locale, ResourceBundle bundle) {
        activeLocale = normalize(locale);
        activeBundle = bundle;
    }

    /**
     * {@link ResourceBundle.Control} that always reads {@code .properties} files as UTF-8
     * and disables fallback to the JVM default locale.
     */
    static final ResourceBundle.Control UTF8_NO_FALLBACK = new ResourceBundle.Control() {
        @Override
        public List<String> getFormats(String baseName) {
            return FORMAT_PROPERTIES;
        }

        @Override
        public Locale getFallbackLocale(String baseName, Locale locale) {
            return null;
        }

        @Override
        public ResourceBundle newBundle(String baseName, Locale locale, String format,
                                        ClassLoader loader, boolean reload)
                throws IllegalAccessException, InstantiationException, IOException {
            String bundleName = toBundleName(baseName, locale);
            String resourceName = toResourceName(bundleName, "properties");
            InputStream stream = null;
            if (reload) {
                URL url = loader.getResource(resourceName);
                if (url != null) {
                    URLConnection conn = url.openConnection();
                    if (conn != null) {
                        conn.setUseCaches(false);
                        stream = conn.getInputStream();
                    }
                }
            } else {
                stream = loader.getResourceAsStream(resourceName);
            }
            if (stream == null) return null;
            try (InputStream in = stream;
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return new PropertyResourceBundle(reader);
            }
        }
    };

    static {
        init();
    }
}
