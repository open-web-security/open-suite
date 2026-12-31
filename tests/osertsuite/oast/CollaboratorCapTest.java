package osertsuite.oast;

import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Recorded interactions are retained up to a bound: a target flooding
 * callbacks for a planted hostname must not grow the suite's memory
 * (and the per-poll copy cost of the whole history) without limit.
 * The oldest go first; the newest are kept.
 */
public final class CollaboratorCapTest {

    private static Interaction interaction(int i) {
        return new Interaction("dns", "host" + i + ".example.com", "192.0.2.1", "", "req" + i, "", "");
    }

    public void run() {
        Harness.suite("collaborator retention cap");

        Harness.test("what an interaction holds of a raw request or response is bounded in size", () -> {
            Interaction big = new Interaction("http", "x.example.com", "192.0.2.1", "", "a".repeat(Interaction.MOST_RAW_CHARS * 3), "b".repeat(Interaction.MOST_RAW_CHARS + 1), "");
            Expect.isTrue(big.rawRequest().length() < Interaction.MOST_RAW_CHARS + 100, "request cut: " + big.rawRequest().length());
            Expect.isTrue(big.rawRequest().contains("[cut"), "and says so");
            Expect.isTrue(big.rawResponse().length() < Interaction.MOST_RAW_CHARS + 100, "response cut");
            String edge = "c".repeat(Interaction.MOST_RAW_CHARS);
            Expect.equal(new Interaction("http", "x", "y", "", edge, "", "").rawRequest(), edge, "at the limit it is whole");
        });

        Harness.test("interactions past the cap drop the oldest and keep the newest", () -> {
            try {
                Collaborator c = new Collaborator(new Settings());
                Method record = Collaborator.class.getDeclaredMethod("record", List.class);
                record.setAccessible(true);
                List<Interaction> batch = new ArrayList<>();
                for (int i = 0; i < Collaborator.MAX_INTERACTIONS + 2000; i++) batch.add(interaction(i));
                record.invoke(c, batch);
                List<Interaction> kept = c.interactions();
                Expect.isTrue(kept.size() <= Collaborator.MAX_INTERACTIONS,
                        "retained " + kept.size() + " of " + batch.size());
                Expect.equal(kept.get(kept.size() - 1).fullId(), "host" + (batch.size() - 1) + ".example.com",
                        "the newest interaction is kept");
                Expect.isFalse(kept.stream().anyMatch(i -> i.fullId().equals("host0.example.com")),
                        "the oldest interactions are dropped first");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
