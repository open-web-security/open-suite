package opensuite.i18n;

import opensuite.core.Settings;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;
import opensuite.ui.Theme;

import java.util.Locale;

/** Tests for {@link I18n} bundle loading, fallback, template formatting, precedence, persistence and CJK font selection. */
public final class I18nTest {

    public void run() {
        Harness.suite("i18n");

        Harness.test("UTF-8 bundle lookup translates present keys and falls back to English when missing or blank", () -> {
            try {
                I18n.load("opensuite.i18n.test_messages", Locale.SIMPLIFIED_CHINESE, I18nTest.class.getClassLoader());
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
                I18n.load("opensuite.i18n.test_messages", Locale.ENGLISH, I18nTest.class.getClassLoader());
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
                I18n.load("opensuite.i18n.test_messages", Locale.SIMPLIFIED_CHINESE, I18nTest.class.getClassLoader());
                Expect.equal(I18n.t("Don't save {0}", "work.osuite"), "不要保存 work.osuite",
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
                    "explicit -Dopensuite.lang=system follows system locale over env and user setting");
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
    }
}
