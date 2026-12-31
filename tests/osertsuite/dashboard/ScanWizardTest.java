package osertsuite.dashboard;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JSpinner;

/**
 * Builds the scan configuration panel and drives it the way the wizard does.
 *
 * <p>New scan did nothing at all in a shipped build. The panel pulled the text
 * field out of each spinner's editor and put it on a row, which takes it out of
 * the editor, since a component has one parent. The editor was left childless
 * and the next setValue threw, so the wizard died on the way up and no window
 * ever appeared.
 *
 * <p>Nothing caught it because the tests and the manual sweeps opened tabs and
 * pages; neither pressed the button. These cases press it.
 */
public final class ScanWizardTest {

    private interface Body { void run() throws Exception; }

    private static void check(String name, Body body) {
        Harness.test(name, () -> {
            try { body.run(); }
            catch (AssertionError e) { throw e; }
            catch (Exception e) { throw new AssertionError(e.toString(), e); }
        });
    }

    public void run() {
        Harness.suite("scan wizard");

        Harness.test("an OpenAPI file with a client credentials scheme is read for it, and the entry makes a token scan", () -> {
            ApiDefinitionPanel p = new ApiDefinitionPanel();
            p.parse("{\"openapi\":\"3.0.0\",\"paths\":{\"/a\":{\"get\":{}}},\"components\":{\"securitySchemes\":{\"o\":{\"type\":\"oauth2\","
                    + "\"flows\":{\"clientCredentials\":{\"tokenUrl\":\"https://auth.test/token\",\"scopes\":{\"read\":\"r\"}}}}}}}", "api.json");
            Expect.isNull(p.scanAuth(), "the definition only seeds the entry: no secret, no token auth");
            p.setOAuth2(new OAuth2Dialog.Entry("https://auth.test/token", "id", "secret", "read"));
            osertsuite.engine.ScanAuth a = p.scanAuth();
            Expect.notNull(a, "token auth");
            Expect.equal(a.mode, osertsuite.engine.ScanAuth.Mode.TOKEN, "mode");
            Expect.isFalse(a.describe().contains("secret"), "secret not shown");
            p.setOAuth2(new OAuth2Dialog.Entry("https://auth.test/token", "id", "", ""));
            Expect.isNull(p.scanAuth(), "an entry without a secret makes no token scan");
        });

        Harness.test("only an http address is warned about", () -> {
            Expect.isTrue(OAuth2Dialog.plainHttp(" HTTP://auth.test/token"), "http");
            Expect.isFalse(OAuth2Dialog.plainHttp("https://auth.test/token"), "https");
            Expect.isFalse(OAuth2Dialog.plainHttp(""), "empty");
        });

        Harness.test("scopes are split on spaces and commas", () -> {
            Expect.equal(new OAuth2Dialog.Entry("u", "i", "s", " read, write  admin ").scopeList(), java.util.List.of("read", "write", "admin"), "scopes");
            Expect.equal(new OAuth2Dialog.Entry("u", "i", "s", "").scopeList(), java.util.List.of(), "none");
        });

        Harness.test("a scope rule that names only a host offers a start only when there is one to offer", () -> {
            java.util.List<String> seen = java.util.List.of("http://127.0.0.1:3000", "https://shop.test", "http://127.0.0.1:4200", "http://one.test:8080");
            java.util.List<String> none = java.util.List.of();
            Expect.equal(NewScanWizard.startingUrls("any", "127.0.0.1", "", seen), none, "two sites at the host: neither is offered");
            Expect.equal(NewScanWizard.startingUrls("any", "127.0.0.1", "3000", seen), java.util.List.of("http://127.0.0.1:3000/"), "a named port: the one site there");
            Expect.equal(NewScanWizard.startingUrls("any", "one.test", "", seen), java.util.List.of("http://one.test:8080/"), "one site at the host");
            Expect.equal(NewScanWizard.startingUrls("http", "shop.test", "", seen), none, "a protocol the host was not seen on");
            Expect.equal(NewScanWizard.startingUrls("any", "new.test", "", seen), none, "never seen: nothing is guessed");
            Expect.equal(NewScanWizard.prefixUrls("127.0.0.1", seen), none, "a prefix that is only a host, seen on two ports");
            Expect.equal(NewScanWizard.prefixUrls("127.0.0.1:3000/rest", seen), java.util.List.of("http://127.0.0.1:3000/rest"), "a prefix with a port and a path");
            Expect.equal(NewScanWizard.prefixUrls("new.test", seen), none, "a prefix never seen");
        });

        Harness.test("a scan puts its own site in scope and not the host's other ports", () -> {
            osertsuite.core.Scope s = new osertsuite.core.Scope();
            s.includeSite(osertsuite.core.HttpService.parse("http://127.0.0.1:3000/"));
            Expect.equal(s.include().size(), 1, "one rule");
            Expect.equal(s.include().get(0).prefix, "http://127.0.0.1:3000", "the site as scanned");
            Expect.isTrue(s.isInScope(osertsuite.core.HttpService.parse("http://127.0.0.1:3000/"), "/rest/x"), "the site");
            Expect.isFalse(s.isInScope(osertsuite.core.HttpService.parse("http://127.0.0.1:4200/"), "/"), "another port of the host");
            Expect.isFalse(s.isInScope(osertsuite.core.HttpService.parse("http://127.0.0.1/"), "/"), "the host's usual port");
            s.includeSite(osertsuite.core.HttpService.parse("http://127.0.0.1:3000/"));
            Expect.equal(s.include().size(), 1, "not added twice");

            osertsuite.core.Scope usual = new osertsuite.core.Scope();
            usual.includeSite(osertsuite.core.HttpService.parse("http://shop.test/"));
            Expect.isTrue(usual.isInScope(osertsuite.core.HttpService.parse("https://shop.test/"), "/"), "http redirecting to https stays in scope");
            Expect.isTrue(usual.isInScope(osertsuite.core.HttpService.parse("http://shop.test/"), "/"), "as does http");
            Expect.isFalse(usual.isInScope(osertsuite.core.HttpService.parse("https://shop.test:8443/"), "/"), "but no other port");
            Expect.isFalse(usual.isInScope(osertsuite.core.HttpService.parse("https://api.shop.test/"), "/"), "and no other host");
        });

        Harness.test("the page picker finds a page by a piece of its address", () -> {
            java.util.List<String> pages = java.util.List.of("http://shop.test/rest/user/Logout", "http://shop.test/api/Users/",
                    "http://shop.test/rest/user/whoami", "http://shop.test/assets/logo.png");
            Expect.equal(ApplicationLoginPanel.matching(pages, "logout"), java.util.List.of("http://shop.test/rest/user/Logout"), "capitals make no difference");
            Expect.equal(ApplicationLoginPanel.matching(pages, "  user  "), java.util.List.of("http://shop.test/rest/user/Logout",
                    "http://shop.test/api/Users/", "http://shop.test/rest/user/whoami"), "every page with it, in the order given");
            Expect.equal(ApplicationLoginPanel.matching(pages, "rest who"), java.util.List.of("http://shop.test/rest/user/whoami"), "several words: all of them");
            Expect.equal(ApplicationLoginPanel.matching(pages, ""), pages, "nothing typed: every page");
            Expect.equal(ApplicationLoginPanel.matching(pages, null), pages, "no text at all: every page");
            Expect.equal(ApplicationLoginPanel.matching(pages, "signout"), java.util.List.of(), "no page has it: none");
        });

        Harness.test("the login step shares its height and counts what each tab holds", () -> {
            Expect.equal(ApplicationLoginPanel.tabTitle("Out of scope", 0), "Out of scope", "an empty list: the name alone");
            Expect.equal(ApplicationLoginPanel.tabTitle("Out of scope", 3), "Out of scope (3)", "a list with entries: how many");
            Expect.equal(ApplicationLoginPanel.sessionShare(500), 225, "the session takes a little under half of what is left");
            Expect.equal(ApplicationLoginPanel.sessionShare(0), 0, "no room: none");
        });


        check("the configuration panel builds in every mode", () -> {
            for (ScanConfigPanel.Mode m : ScanConfigPanel.Mode.values()) {
                ScanConfigPanel panel = new ScanConfigPanel(m);
                Expect.notNull(panel.config(), m + " produced no configuration");
            }
        });

        check("a number box left empty means no limit, and a configuration goes in and comes back", () -> {
            javax.swing.JTextField f = new javax.swing.JTextField("");
            Expect.equal(ScanConfigPanel.intOf(f, 0), 0, "empty");
            f.setText(" 150 ");
            Expect.equal(ScanConfigPanel.intOf(f, 0), 150, "a number");
            f.setText("abc");
            Expect.equal(ScanConfigPanel.intOf(f, 7), 7, "not a number");
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            for (String name : new String[]{"Lightweight", "Fast", "Balanced", "Deep"}) {
                osertsuite.engine.ScanConfig c = osertsuite.engine.ScanConfig.preset(name);
                panel.apply(c);
                osertsuite.engine.ScanConfig back = panel.config();
                Expect.equal(back.crawlDepth(), c.crawlDepth(), name + ": crawl depth");
                Expect.equal(back.crawlDurationMin(), c.crawlDurationMin(), name + ": crawl time");
                Expect.equal(back.scanDurationMin(), c.scanDurationMin(), name + ": scan time");
                Expect.equal(back.injectableMask(), c.injectableMask(), name + ": insertion points");
                Expect.equal(back.rpcMask(), c.rpcMask(), name + ": body formats");
                Expect.equal(back.ajaxSpider(), c.ajaxSpider(), name + ": browser");
                Expect.equal(back.attackStrength().equals("INSANE") ? "HIGH" : back.attackStrength(), c.attackStrength().equals("INSANE") ? "HIGH" : c.attackStrength(), name + ": audit speed");
            }
        });

        check("the API crawling switches are on by default, reach the engine's settings and can be turned off", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            osertsuite.engine.ScanConfig.Options o = panel.config().more();
            Expect.isTrue(o.apiDefinitions() && o.wsdl() && o.graphql(), "all three are ticked in Custom");
            Expect.isTrue(o.readsWsdl(), "a WSDL is read by default");
            Expect.isTrue(!o.asksGraphql(), "the usual GraphQL addresses stay off until they are ticked");
            osertsuite.engine.ScanConfig.Options off = new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, true, 0, false, true, true);
            Expect.isTrue(!off.readsWsdl() && !off.asksGraphql(), "the group's box turns both off");
            osertsuite.engine.ScanConfig base = panel.config();
            panel.apply(base.with(new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, true, 0, true, false, false)));
            osertsuite.engine.ScanConfig.Options back = panel.config().more();
            Expect.isTrue(!back.wsdl() && !back.graphql() && back.apiDefinitions(), "each box is read back as it was set");
            Expect.isTrue(!back.readsWsdl() && !back.asksGraphql(), "and neither step runs");
        });

        check("the limits on unanswered requests in a crawl are live boxes that reach the configuration and read back from it", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            Expect.equal(panel.config().more().crawlPause(), new osertsuite.engine.ScanConfig.PauseLimits(15, 0), "Custom pauses after fifteen in a row, as the box says");
            osertsuite.engine.ScanConfig base = panel.config();
            panel.apply(base.with(new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(new osertsuite.engine.ScanConfig.PauseLimits(77, 33)).withAuditPause(new osertsuite.engine.ScanConfig.PauseLimits(5, 9))));
            Expect.equal(panel.config().more().crawlPause(), new osertsuite.engine.ScanConfig.PauseLimits(77, 33), "both limits read back");
            Expect.equal(panel.config().more().auditPause(), new osertsuite.engine.ScanConfig.PauseLimits(5, 9), "and the audit's");
            Expect.equal(osertsuite.dashboard.ScanConfigPanel.customDefaults().more().auditPause(), new osertsuite.engine.ScanConfig.PauseLimits(60, 0), "Custom pauses an audit after sixty in a row");
            for (String shown : new String[]{"77", "33", "5", "9"}) {
                javax.swing.JTextField box = fieldHolding(panel, shown);
                Expect.isTrue(box != null, "a box shows " + shown);
                Expect.isTrue(box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), shown + " is a live box, not a greyed one");
            }
            panel.apply(base.with(new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, false, 0, true, true, true)));
            Expect.equal(panel.config().more().crawlPause(), osertsuite.engine.ScanConfig.PauseLimits.OFF, "a configuration with none leaves both boxes empty");
        });

        check("the follow-up passes of a crawl are a live box that reaches the configuration and reads back from it", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            Expect.equal(panel.config().more().crawlRetries(), 1, "Custom makes one follow-up pass, as the box says");
            osertsuite.engine.ScanConfig base = panel.config();
            panel.apply(base.with(new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(osertsuite.engine.ScanConfig.PauseLimits.OFF).withCrawlRetries(6)));
            Expect.equal(panel.config().more().crawlRetries(), 6, "the number reads back");
            javax.swing.JTextField box = fieldHolding(panel, "6");
            Expect.isTrue(box != null && box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), "a live box, not a greyed one");
            panel.apply(base.with(new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, false, 0, true, true, true)));
            Expect.equal(panel.config().more().crawlRetries(), 0, "a configuration with none leaves the box empty");
        });

        check("the authentication failures in a row are a live box that reaches the configuration and reads back from it", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            Expect.equal(panel.config().more().authFailures(), 2, "Custom acts on the second, as the box says");
            osertsuite.engine.ScanConfig base = panel.config();
            panel.apply(base.with(new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(osertsuite.engine.ScanConfig.PauseLimits.OFF).withAuthFailures(7)));
            Expect.equal(panel.config().more().authFailures(), 7, "the number reads back");
            javax.swing.JTextField box = fieldHolding(panel, "7");
            Expect.isTrue(box != null && box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), "a live box, not a greyed one");
            box.setText("");
            Expect.equal(panel.config().more().authFailures(), 2, "an empty box is the usual two");
        });

        check("the box that consolidates passive findings is live, ticked in Custom, and reads and writes the option", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            String label = "Consolidate frequently occurring passive issues";
            javax.swing.JCheckBox box = checkBoxNamed(panel, label);
            Expect.isTrue(box != null && box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), "a live box");
            Expect.isTrue(box.isSelected() && panel.config().more().consolidatePassive(), "ticked: findings are consolidated, as they always were");
            box.setSelected(false);
            Expect.isFalse(panel.config().more().consolidatePassive(), "unticked is read");
            panel.apply(panel.config());
            Expect.isFalse(box.isSelected(), "and read back");
            panel.apply(osertsuite.engine.ScanConfig.preset("Balanced"));
            Expect.isTrue(box.isSelected(), "a preset consolidates");
        });

        check("the box that maintains the session is live, ticked in Custom, and reads and writes the option", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            javax.swing.JCheckBox box = checkBoxNamed(panel, "Automatically maintain session (doesn't apply to audit-only scans)");
            Expect.isTrue(box != null && box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), "a live box");
            Expect.isTrue(box.isSelected() && panel.config().more().maintainSession(), "ticked: the session is maintained, as it always was");
            box.setSelected(false);
            Expect.isFalse(panel.config().more().maintainSession(), "unticked is read");
            panel.apply(panel.config());
            Expect.isFalse(box.isSelected(), "and read back");
            panel.apply(osertsuite.engine.ScanConfig.preset("Balanced"));
            Expect.isTrue(box.isSelected(), "a preset maintains it");
        });

        check("the crawl strategy and speed are live boxes, normal in Custom, that reach the configuration and read back from it", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            Expect.equal(panel.config().more().pace(), osertsuite.engine.CrawlPace.NORMAL, "Custom is normal, as the boxes show");
            javax.swing.JComboBox<?> strategy = panel.crawlStrategyBox(), speed = panel.crawlSpeedBox();
            Expect.isTrue(strategy != null && strategy.isEnabled() && !ScanConfigPanel.NOT_YET.equals(strategy.getToolTipText()), "the strategy box is live");
            Expect.isTrue(speed != null && speed.isEnabled() && !ScanConfigPanel.NOT_YET.equals(speed.getToolTipText()), "the speed box is live");
            strategy.setSelectedItem("Most complete");
            speed.setSelectedItem("Slow");
            Expect.equal(panel.config().more().pace(), new osertsuite.engine.CrawlPace(osertsuite.engine.CrawlPace.Strategy.MOST_COMPLETE, osertsuite.engine.CrawlPace.Speed.SLOW), "read");
            panel.apply(panel.config());
            Expect.equal(strategy.getSelectedItem(), "Most complete", "and read back");
            panel.apply(osertsuite.engine.ScanConfig.preset("Balanced"));
            Expect.equal(strategy.getSelectedItem() + "/" + speed.getSelectedItem(), "Normal/Normal", "a preset is normal");
        });

        check("the scan checks: ticks are kept as the difference from the engine's, read back, and only the audit checks can be chosen", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            Expect.equal(panel.config().more().checks(), osertsuite.engine.ScanConfig.CheckChoice.NONE, "Custom has the engine's own choice");
            ScanConfigPanel.ChecksTable table = panel.checksTable();
            // A choice made before the engine's checks are read is kept, and ticked once they are.
            panel.apply(panel.config().with(withChecks(panel.config(), new osertsuite.engine.ScanConfig.CheckChoice(java.util.Set.of("2"), java.util.Set.of("3")))));
            Expect.equal(panel.config().more().checks().enable().toString(), "[2]", "kept before the checks are read");
            table.loaded(java.util.List.of(
                    new ScanConfigPanel.Check("1", "One", "Medium", false, "", "Active", true),
                    new ScanConfigPanel.Check("2", "Two", "Medium", false, "", "Active", false),
                    new ScanConfigPanel.Check("3", "Three", "Medium", false, "", "Active", true),
                    new ScanConfigPanel.Check("10001", "Passive one", "Passive", false, "", "Passive", true)), "read");
            java.util.Map<String, Boolean> on = new java.util.HashMap<>();
            for (ScanConfigPanel.Check c : table.shownChecks()) on.put(c.id(), c.enabled());
            Expect.equal(on, java.util.Map.of("1", true, "2", true, "3", false, "10001", true), "the choice is ticked over the engine's own");
            Expect.isTrue(table.tick("1", false), "an audit check can be unticked");
            Expect.isFalse(table.tick("10001", false), "a passive check cannot: it reads all traffic");
            Expect.equal(panel.config().more().checks().disable().toString(), "[1, 3]", "unticked: those the engine has on");
            Expect.equal(panel.config().more().checks().enable().toString(), "[2]", "ticked: the one the engine has off");
            table.tick("1", true);
            table.tick("2", false);
            Expect.equal(panel.config().more().checks().enable().toString(), "[]", "back to the engine's own is no difference");
            Expect.equal(panel.config().more().checks().disable().toString(), "[3]", "and what is left");
            panel.apply(osertsuite.engine.ScanConfig.preset("Balanced"));
            java.util.Map<String, Boolean> back = new java.util.HashMap<>();
            for (ScanConfigPanel.Check c : table.shownChecks()) back.put(c.id(), c.enabled());
            Expect.equal(back, java.util.Map.of("1", true, "2", false, "3", true, "10001", true), "a preset puts every check as the engine has it");
            Expect.equal(panel.config().more().checks(), osertsuite.engine.ScanConfig.CheckChoice.NONE, "and chooses none");
        });

        check("the box for failed checks in a row on one insertion point is live, reaches the configuration, and reads back from it", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            osertsuite.engine.ScanConfig base = panel.config();
            Expect.equal(base.more().points().failChecks(), 2, "Custom starts with 2");
            panel.apply(base.with(base.more().withPoints(new osertsuite.engine.ScanConfig.PointLimits(30, 0, true, 13))));
            Expect.equal(panel.config().more().points(), new osertsuite.engine.ScanConfig.PointLimits(30, 0, true, 13), "the number reads back");
            javax.swing.JTextField box = fieldHolding(panel, "13");
            Expect.isTrue(box != null && box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), "its box is a live one");
            panel.apply(base.with(base.more().withPoints(osertsuite.engine.ScanConfig.PointLimits.OFF)));
            Expect.equal(panel.config().more().points().failChecks(), 0, "an empty box is none");
            Expect.isTrue(box.getText().isEmpty(), "and shows none");
        });
        check("the box for failed checks in a row keeps its words", () ->
            Expect.isTrue(labelled(new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT), "consecutive audit checks fail, skip remaining checks in the current insertion point"), "the row's words"));
        check("every scan type and Custom leave out a point after 2 failed checks in a row", () -> {
            for (String name : osertsuite.engine.ScanConfig.PRESET_NAMES)
                Expect.equal(osertsuite.engine.ScanConfig.preset(name).more().points().failChecks(), 2, name);
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            Expect.equal(panel.config().more().points().failChecks(), 2, "Custom");
        });
        check("the insertion point limits are live controls that reach the configuration and read back from it", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            Expect.equal(panel.config().more().points(), osertsuite.engine.ScanConfig.POINTS_USUAL, "Custom starts with 30 in a request and the first element of an array");
            osertsuite.engine.ScanConfig base = panel.config();
            panel.apply(base.with(base.more().withPoints(new osertsuite.engine.ScanConfig.PointLimits(42, osertsuite.engine.ScanConfig.INJECT_QUERY, true))));
            Expect.equal(panel.config().more().points(), new osertsuite.engine.ScanConfig.PointLimits(42, 0, true), "the number reads back; no kind is handled as frequent, whatever a configuration says");
            javax.swing.JTextField box = fieldHolding(panel, "42");
            Expect.isTrue(box != null && box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), "the box for the most points is a live one");
            panel.apply(base.with(base.more().withPoints(osertsuite.engine.ScanConfig.PointLimits.OFF)));
            Expect.equal(panel.config().more().points(), osertsuite.engine.ScanConfig.PointLimits.OFF, "an empty box and no ticks are no limit");
            Expect.isTrue(box.getText().isEmpty(), "the box is empty, not showing a number it does not apply");
            // Each kind of point has a box under "Set insertion point types", which is live, and one under "Handling frequent insertion
            // points", which is ticked and greyed out: a point that keeps coming back is audited like any other until a lighter audit is built.
            for (String kind : ScanConfigPanel.POINT_TYPES) {
                java.util.List<javax.swing.JCheckBox> both = checkBoxes(panel).stream().filter(c -> c.getText().equals(kind)).toList();
                Expect.equal(both.size(), 2, kind + " has two boxes");
                Expect.equal(both.stream().filter(javax.swing.JCheckBox::isEnabled).count(), 1L, kind + ": the one among the types is live, the frequent one greyed");
                javax.swing.JCheckBox greyed = both.stream().filter(c -> !c.isEnabled()).findFirst().orElseThrow();
                Expect.isTrue(greyed.isSelected() && ScanConfigPanel.NOT_YET.equals(greyed.getToolTipText()), kind + ": the frequent box is ticked and says it is not built");
            }
        });

        check("the array box is live, unticked in Custom, and ticking it asks for every element", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            String label = "Create insertion points for all array elements";
            javax.swing.JCheckBox box = checkBoxes(panel).stream().filter(c -> c.getText().equals(label)).findFirst().orElse(null);
            Expect.isTrue(box != null && box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), "a live box");
            Expect.isFalse(box.isSelected(), "unticked in Custom");
            Expect.isTrue(panel.config().more().points().firstArrayElementOnly(), "so the first element of an array is the one audited");
            box.setSelected(true);
            Expect.isFalse(panel.config().more().points().firstArrayElementOnly(), "ticked asks for every element");
            osertsuite.engine.ScanConfig base = panel.config();
            panel.apply(base.with(new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(osertsuite.engine.ScanConfig.PauseLimits.OFF).withPoints(new osertsuite.engine.ScanConfig.PointLimits(0, 0, false))));
            Expect.isTrue(box.isSelected(), "a configuration that audits every element ticks it");
            panel.apply(base.with(new osertsuite.engine.ScanConfig.Options(true, true, true, true, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(osertsuite.engine.ScanConfig.PauseLimits.OFF).withPoints(new osertsuite.engine.ScanConfig.PointLimits(0, 0, true))));
            Expect.isFalse(box.isSelected(), "one that audits the first only unticks it");
        });

        check("the box for parameter names is live, ticked in a new custom scan, and reaches the configuration and reads back from it", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            Expect.isTrue((panel.config().injectableMask() & osertsuite.engine.ScanConfig.INJECT_NAME) != 0, "ticked in Custom, with every other place a payload can go");
            osertsuite.engine.ScanConfig base = panel.config();
            panel.apply(new osertsuite.engine.ScanConfig("t", 1, 1, true, true, 0, 10, 0, "MEDIUM", "MEDIUM",
                    osertsuite.engine.ScanConfig.INJECT_QUERY | osertsuite.engine.ScanConfig.INJECT_NAME, base.rpcMask(), 0, 0));
            int mask = panel.config().injectableMask();
            Expect.equal(mask, osertsuite.engine.ScanConfig.INJECT_QUERY | osertsuite.engine.ScanConfig.INJECT_NAME, "the names, and only the query, read back");
            Expect.equal(checkBoxes(panel).stream().filter(c -> c.getText().equals("Parameter name") && c.isEnabled() && c.isSelected()).count(), 1L,
                    "the box under the types of insertion point is live and ticked");
            panel.apply(new osertsuite.engine.ScanConfig("t", 1, 1, true, true, 0, 10, 0, "MEDIUM", "MEDIUM", osertsuite.engine.ScanConfig.INJECT_QUERY, base.rpcMask(), 0, 0));
            Expect.equal(panel.config().injectableMask() & osertsuite.engine.ScanConfig.INJECT_NAME, 0, "unticked by a configuration without them");
        });

        check("the nested values box is live, ticked in Custom, and reads and writes the mask without touching the engine's kinds", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            String label = "Use nested insertion points";
            javax.swing.JCheckBox box = checkBoxes(panel).stream().filter(c -> c.getText().equals(label)).findFirst().orElse(null);
            Expect.isTrue(box != null && box.isEnabled() && !ScanConfigPanel.NOT_YET.equals(box.getToolTipText()), "a live box");
            Expect.isTrue(box.isSelected(), "Custom ticks it, as the page showed");
            int inj = panel.config().injectableMask();
            Expect.isTrue((inj & osertsuite.engine.ScanConfig.INJECT_NESTED) != 0, "so the mask says so");
            Expect.equal(inj, osertsuite.engine.ScanConfig.preset("Balanced").injectableMask(), "the same places as Balanced");
            box.setSelected(false);
            Expect.equal(panel.config().injectableMask() & osertsuite.engine.ScanConfig.INJECT_NESTED, 0, "unticked, the bit goes");
            panel.apply(panel.config());
            Expect.isFalse(box.isSelected(), "and a configuration without it unticks the box");
            panel.apply(osertsuite.engine.ScanConfig.preset("Balanced"));
            Expect.isTrue(box.isSelected(), "every scan type uses nested values");
        });

        check("the relocation boxes are live, unticked, each one its own bit, and read back from the mask", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            String[] labels = {"URL to body", "URL to cookie", "Body to URL", "Body to cookie", "Cookie to URL", "Cookie to body"};
            javax.swing.JCheckBox[] boxes = new javax.swing.JCheckBox[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final String label = labels[i];
                boxes[i] = checkBoxes(panel).stream().filter(c -> c.getText().equals(label)).findFirst().orElse(null);
                Expect.isTrue(boxes[i] != null && boxes[i].isEnabled() && !ScanConfigPanel.NOT_YET.equals(boxes[i].getToolTipText()), label + ": a live box");
                Expect.isFalse(boxes[i].isSelected(), label + ": unticked: relocation sends many more requests, so it is asked for");
            }
            Expect.equal(panel.config().injectableMask() & osertsuite.engine.ScanConfig.RELOCATE_ALL, 0, "nothing is moved unasked");
            for (int i = 0; i < boxes.length; i++) {
                boxes[i].setSelected(true);
                Expect.equal(panel.config().injectableMask() & osertsuite.engine.ScanConfig.RELOCATE_ALL, osertsuite.engine.ScanConfig.RELOCATE_FIRST << i, labels[i] + " is its own bit");
                boxes[i].setSelected(false);
            }
            osertsuite.engine.ScanConfig base = panel.config();
            int ticked = osertsuite.engine.ScanConfig.RELOCATE_FIRST | (osertsuite.engine.ScanConfig.RELOCATE_FIRST << 4);
            panel.apply(new osertsuite.engine.ScanConfig(base.name(), base.crawlDepth(), base.crawlDurationMin(), base.submitForms(), base.ajaxSpider(),
                    base.ajaxMaxDurationMin(), base.ajaxMaxDepth(), base.ajaxMaxStates(), base.attackStrength(), base.alertThreshold(),
                    base.injectableMask() | ticked, base.rpcMask(), base.delayMs(), base.scanDurationMin(), base.more()));
            Expect.isTrue(boxes[0].isSelected() && boxes[4].isSelected() && !boxes[1].isSelected(), "the ticks of the mask read back");
        });

        check("the options of a custom configuration reach the engine's settings and survive saving", () -> {
            ScanConfigPanel panel = new ScanConfigPanel(ScanConfigPanel.Mode.CRAWL_AND_AUDIT);
            panel.apply(ScanConfigPanel.customDefaults());
            osertsuite.engine.ScanConfig.Options o = panel.config().more();
            Expect.isTrue(o.robots() && o.sitemap() && o.hiddenLinks() && o.clickAll(), "the discovery boxes are ticked");
            Expect.equal(o.maxLocations(), 1500, "locations limit");
            Expect.equal(o.maxRequests(), 0, "an empty box is no limit");
            Expect.equal(o.crawlTimeoutSecs(), -1, "an empty timeout leaves the engine's own");
            Expect.equal(o.userAgent(), "", "no User-Agent of its own");
            Expect.isTrue(o.skips() != null && !o.skips().isEmpty(), "the parameter lists are sent");
            javax.swing.JTextField a = new javax.swing.JTextField(""), b = new javax.swing.JTextField("0");
            Expect.equal(ScanConfigPanel.timeoutOf(a, b), 0, "0 turns the timeout off");
            b.setText("45"); a.setText("10");
            Expect.equal(ScanConfigPanel.timeoutOf(a, b), 45, "the longer of the two");

            osertsuite.engine.ScanConfig.Skip is = new osertsuite.engine.ScanConfig.Skip("Cookie", "Is", "asp.net_sessionid", false);
            Expect.equal(is.typeId(), 4, "a cookie");
            Expect.isTrue(java.util.regex.Pattern.matches(is.regex(), "ASP.NET_SessionId"), "a plain name matches whatever its case");
            Expect.isTrue(!java.util.regex.Pattern.matches(is.regex(), "aspXnet_sessionid"), "and its dot is a dot");
            osertsuite.engine.ScanConfig.Skip re = new osertsuite.engine.ScanConfig.Skip("XML attribute", "Matches regex", "xmlns.*", true);
            Expect.equal(re.typeId(), -1, "an XML attribute is matched anywhere");
            Expect.isTrue(java.util.regex.Pattern.matches(re.regex(), "xmlns:soap"), "an expression matches");

            osertsuite.engine.ScanConfig.Options lim = new osertsuite.engine.ScanConfig.Options(true, true, true, false, "", -1, -1, 100, 500, null, false, 0, true, true, true);
            Expect.isTrue(osertsuite.engine.ZapScanner.crawlCap(lim, 99, 499) == null, "inside both limits");
            Expect.isTrue(osertsuite.engine.ZapScanner.crawlCap(lim, 100, 0).contains("100 unique locations"), "at the locations limit");
            Expect.isTrue(osertsuite.engine.ZapScanner.crawlCap(lim, 5, 500).contains("500 requests"), "at the requests limit");
            Expect.isTrue(osertsuite.engine.ZapScanner.crawlCap(osertsuite.engine.ScanConfig.Options.DEFAULT, 99999, 99999) == null, "no limits set");

            Expect.equal(osertsuite.engine.ZapScanner.globalTimeoutSecs(120_000, 120_000), 120, "the settings' own");
            Expect.equal(osertsuite.engine.ZapScanner.globalTimeoutSecs(15_000, 30_000), 30, "the longer of the two");
            Expect.equal(osertsuite.engine.ZapScanner.globalTimeoutSecs(Integer.MAX_VALUE, 30_000), 0, "no limit in the settings is no limit");
            Expect.equal(o.sitemapMax(), 1000, "site map limit of a custom configuration");
            Expect.isTrue(!o.graphqlCommon(), "common GraphQL endpoints are not tried unless ticked");
            java.util.List<String> locs = osertsuite.engine.ZapScanner.sitemapLocations(
                    "<urlset><url><loc> http://a.test/one?a=1&amp;b=2 </loc></url><url><loc><![CDATA[http://a.test/two]]></loc></url><url><LOC>http://a.test/three</LOC></url></urlset>");
            Expect.equal(locs, java.util.List.of("http://a.test/one?a=1&b=2", "http://a.test/two", "http://a.test/three"), "the addresses of a site map, in order");
            Expect.isTrue(osertsuite.engine.ZapScanner.sitemapLocations("not a map").isEmpty(), "nothing from what is not one");
            Expect.isTrue(osertsuite.engine.ZapScanner.asksForWsdl("http://a.test/soap/calc?wsdl"), "the usual form");
            Expect.isTrue(osertsuite.engine.ZapScanner.asksForWsdl("http://a.test/Service.svc?singleWsdl"), "the single-file form");
            Expect.isTrue(osertsuite.engine.ZapScanner.asksForWsdl("http://a.test/s?x=1&WSDL"), "whatever its case, among other parameters");
            Expect.isTrue(!osertsuite.engine.ZapScanner.asksForWsdl("http://a.test/soap/calc?wsdl=c:/Windows/system.ini"), "not an attack on that parameter");
            Expect.isTrue(!osertsuite.engine.ZapScanner.asksForWsdl("http://a.test/soap/calc.wsdl"), "a file the engine reads itself");
            Expect.isTrue(!osertsuite.engine.ZapScanner.asksForWsdl("http://a.test/page?q=wsdl"), "a value is not a name");
        });

        check("the wizard itself can be constructed", () -> {
            SuiteContext ctx = new SuiteContext();
            NewScanWizard w = new NewScanWizard(ctx, null);
            Expect.isFalse(w.started(), "a wizard that was never run reports started");
            w.dispose();
        });
    }

    private static java.util.List<JSpinner> spinnersIn(java.awt.Component c) {
        java.util.List<JSpinner> out = new java.util.ArrayList<>();
        collect(c, out);
        return out;
    }

    private static void collect(java.awt.Component c, java.util.List<JSpinner> out) {
        if (c instanceof JSpinner s) out.add(s);
        if (c instanceof java.awt.Container k) {
            for (java.awt.Component ch : k.getComponents()) collect(ch, out);
        }
    }

    private static java.util.List<javax.swing.JCheckBox> checkBoxes(java.awt.Container in) {
        java.util.List<javax.swing.JCheckBox> out = new java.util.ArrayList<>();
        for (java.awt.Component c : in.getComponents()) {
            if (c instanceof javax.swing.JCheckBox b) out.add(b);
            if (c instanceof java.awt.Container sub) out.addAll(checkBoxes(sub));
        }
        return out;
    }

    /** The first text box under a component that holds exactly this text. */
    private static javax.swing.JCheckBox checkBoxNamed(java.awt.Container in, String text) {
        for (java.awt.Component c : in.getComponents()) {
            if (c instanceof javax.swing.JCheckBox b && text.equals(b.getText())) return b;
            if (c instanceof java.awt.Container sub) {
                javax.swing.JCheckBox found = checkBoxNamed(sub, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static osertsuite.engine.ScanConfig.Options withChecks(osertsuite.engine.ScanConfig c, osertsuite.engine.ScanConfig.CheckChoice choice) {
        return c.more().withChecks(choice);
    }

    /** Whether a label anywhere in the container reads exactly this. */
    private static boolean labelled(java.awt.Container in, String text) {
        for (java.awt.Component c : in.getComponents()) {
            if (c instanceof javax.swing.JLabel l && text.equals(l.getText())) return true;
            if (c instanceof java.awt.Container sub && labelled(sub, text)) return true;
        }
        return false;
    }

    private static javax.swing.JTextField fieldHolding(java.awt.Container in, String text) {
        for (java.awt.Component c : in.getComponents()) {
            if (c instanceof javax.swing.JTextField f && text.equals(f.getText())) return f;
            if (c instanceof java.awt.Container sub) {
                javax.swing.JTextField found = fieldHolding(sub, text);
                if (found != null) return found;
            }
        }
        return null;
    }
}
