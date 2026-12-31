package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** The tab layout model: order, pinning, hiding, tools that come and go, and what is saved. */
public final class TabLayoutTest {

    private static final List<String> TOOLS = List.of("dashboard", "target", "proxy", "intruder", "repeater", "decoder");

    private static TabLayout fresh() { return TabLayout.of(TOOLS, ""); }

    public void run() {
        Harness.suite("tab layout");

        Harness.test("a layout nobody has changed is the registration order, all shown, none pinned", () -> {
            TabLayout l = fresh();
            Expect.equal(l.visible(), TOOLS, "order");
            Expect.isTrue(!l.isCustomised(), "default");
            Expect.equal(l.serialize(), "", "nothing to save");
        });

        Harness.test("a tab moves to the position it is dropped at, the others closing up", () -> {
            TabLayout l = fresh();
            l.move("decoder", 1);
            Expect.equal(l.visible(), List.of("dashboard", "decoder", "target", "proxy", "intruder", "repeater"), "to the front");
            l.move("dashboard", 5);
            Expect.equal(l.visible(), List.of("decoder", "target", "proxy", "intruder", "repeater", "dashboard"), "to the end");
            l.move("proxy", 99);
            Expect.equal(l.visible().get(5), "proxy", "past the end lands last");
            l.move("proxy", -4);
            Expect.equal(l.visible().get(0), "proxy", "before the start lands first");
        });

        Harness.test("moveBy steps a tab one place, and stops at the ends", () -> {
            TabLayout l = fresh();
            l.moveBy("target", 1);
            Expect.equal(l.visible().subList(0, 3), List.of("dashboard", "proxy", "target"), "right");
            l.moveBy("dashboard", -1);
            Expect.equal(l.visible().get(0), "dashboard", "left at the start stays");
        });

        Harness.test("pinned tabs sit first, in their own order, and an unpinned tab cannot be dropped among them", () -> {
            TabLayout l = fresh();
            l.pin("repeater"); l.pin("proxy");
            Expect.equal(l.visible(), List.of("repeater", "proxy", "dashboard", "target", "intruder", "decoder"), "pinned first, in the order pinned");
            l.move("decoder", 0);
            Expect.equal(l.visible().get(2), "decoder", "an unpinned tab stops at the edge of the pinned ones");
            l.move("repeater", 5);
            Expect.equal(l.visible().indexOf("repeater"), 1, "a pinned tab stays among the pinned ones");
            Expect.isTrue(l.isPinned("repeater") && !l.isPinned("decoder"), "flags");
        });

        Harness.test("unpinning puts the tab at the head of the others", () -> {
            TabLayout l = fresh();
            l.pin("repeater");
            l.unpin("repeater");
            Expect.equal(l.visible(), List.of("repeater", "dashboard", "target", "proxy", "intruder", "decoder"), "first of the unpinned");
            Expect.isTrue(!l.isPinned("repeater"), "no longer pinned");
        });

        Harness.test("a hidden tab leaves the strip, keeps its place, and comes back where it was", () -> {
            TabLayout l = fresh();
            Expect.isTrue(l.hide("proxy"), "hidden");
            Expect.equal(l.visible(), List.of("dashboard", "target", "intruder", "repeater", "decoder"), "gone from the strip");
            Expect.equal(l.hiddenTools(), List.of("proxy"), "listed as hidden");
            l.move("decoder", 0);
            l.show("proxy");
            Expect.equal(l.visible(), List.of("decoder", "dashboard", "target", "proxy", "intruder", "repeater"), "back between target and intruder");
        });

        Harness.test("the last visible tab cannot be hidden", () -> {
            TabLayout l = TabLayout.of(List.of("a", "b"), "");
            Expect.isTrue(l.hide("a"), "one hidden");
            Expect.isTrue(!l.hide("b"), "the last one is refused");
            Expect.equal(l.visible(), List.of("b"), "still shown");
        });

        Harness.test("reset gives back the registration order with everything shown and nothing pinned", () -> {
            TabLayout l = fresh();
            l.move("decoder", 0); l.pin("target"); l.hide("proxy");
            l.reset();
            Expect.equal(l.visible(), TOOLS, "order");
            Expect.isTrue(l.hiddenTools().isEmpty() && !l.isPinned("target") && !l.isCustomised(), "plain");
        });

        Harness.test("what is saved is read back as the same layout", () -> {
            TabLayout l = fresh();
            l.move("decoder", 1); l.pin("repeater"); l.hide("target");
            TabLayout back = TabLayout.of(TOOLS, l.serialize());
            Expect.equal(back.visible(), l.visible(), "visible order");
            Expect.equal(back.hiddenTools(), List.of("target"), "hidden");
            Expect.isTrue(back.isPinned("repeater"), "pinned");
            Expect.equal(back.serialize(), l.serialize(), "and saves the same again");
        });

        Harness.test("names with separators in them survive being saved", () -> {
            List<String> names = List.of("a,b", "c;d", "e=f", "100%", "plain");
            TabLayout l = TabLayout.of(names, "");
            l.move("plain", 0); l.hide("c;d"); l.pin("e=f");
            TabLayout back = TabLayout.of(names, l.serialize());
            Expect.equal(back.visible(), l.visible(), "same");
            Expect.equal(back.hiddenTools(), List.of("c;d"), "hidden name");
        });

        Harness.test("a tool that is new since the layout was saved takes its place after the one before it in the default order", () -> {
            TabLayout l = TabLayout.of(List.of("dashboard", "proxy", "repeater"), "");
            l.move("repeater", 0);
            String saved = l.serialize();
            TabLayout back = TabLayout.of(List.of("dashboard", "proxy", "intruder", "repeater"), saved);
            Expect.equal(back.visible(), List.of("repeater", "dashboard", "proxy", "intruder"), "after proxy, its predecessor");
        });

        Harness.test("a tool that is not loaded this time keeps its place in the saved layout for next time", () -> {
            TabLayout l = TabLayout.of(List.of("a", "ext", "b"), "");
            l.move("ext", 3);
            l.hide("a");
            TabLayout without = TabLayout.of(List.of("a", "b"), l.serialize());
            Expect.equal(without.visible(), List.of("b"), "not shown while absent");
            TabLayout again = TabLayout.of(List.of("a", "ext", "b"), without.serialize());
            Expect.equal(again.visible(), List.of("b", "ext"), "back in place with its neighbours' arrangement");
            Expect.equal(again.hiddenTools(), List.of("a"), "and a stays hidden");
        });

        Harness.test("a tool added or removed while the window is open joins or leaves the layout", () -> {
            TabLayout l = fresh();
            l.add("extra");
            Expect.equal(l.visible().get(6), "extra", "last by default");
            l.remove("extra");
            Expect.equal(l.visible(), TOOLS, "gone");
            l.add("extra");
            Expect.equal(l.visible().get(6), "extra", "and back where it was");
        });

        Harness.test("damaged saved text gives the default layout, not an error", () -> {
            for (String bad : new String[] { "garbage", "order=;pinned=;hidden=", "order=%zz", "hidden=dashboard,target,proxy,intruder,repeater,decoder", "\u0000\u0001", "order=x" }) {
                TabLayout l = TabLayout.of(TOOLS, bad);
                Expect.isTrue(l.visible().containsAll(TOOLS), "every tool is there: " + bad.length());
            }
            Expect.equal(TabLayout.of(TOOLS, "garbage").visible(), TOOLS, "garbage is the default");
        });

        Harness.test("a layout that hides every tool shows them all instead", () -> {
            TabLayout l = TabLayout.of(TOOLS, "hidden=dashboard,target,proxy,intruder,repeater,decoder");
            Expect.equal(l.visible(), TOOLS, "nothing left to click on is never the result");
        });

        Harness.test("a hidden tab that followed a pinned one does not end up among the pinned when that one is moved", () -> {
            TabLayout l = TabLayout.of(List.of("A", "X", "B", "C"), "");
            l.pin("A"); l.pin("X");
            l.hide("B");
            l.move("X", 0);
            l.show("B");
            Expect.equal(l.visible(), List.of("X", "A", "B", "C"), "B is still after the pinned tabs");
        });

        Harness.test("where a tab would land is the place it is moved to", () -> {
            TabLayout l = fresh();
            l.pin("proxy");
            Expect.equal(l.landing("decoder", 0), 1, "an unpinned tab stops after the pinned ones");
            Expect.equal(l.landing("proxy", 5), 0, "a pinned tab stays among them");
            Expect.equal(l.landing("ghost", 0), -1, "a tool not on the strip lands nowhere");
            l.move("decoder", 0);
            Expect.equal(l.visible().indexOf("decoder"), 1, "and move puts it there");
        });

        Harness.test("a part of the saved text that this version does not know is skipped, not a reason to drop the layout", () -> {
            TabLayout l = TabLayout.of(TOOLS, "order=decoder,dashboard,target,proxy,intruder,repeater;future=1,2;pinned=;hidden=");
            Expect.equal(l.visible().get(0), "decoder", "the rest is still read");
        });

        Harness.test("when the only tool left to see is one that is not loaded, the tools that are loaded are shown", () -> {
            TabLayout l = TabLayout.of(List.of("a", "b"), "order=a,b,ext;pinned=;hidden=a,b");
            Expect.equal(l.visible(), List.of("a", "b"), "hidden marks of loaded tools are dropped");
        });
    }
}
