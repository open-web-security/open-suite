package opensuite.oast;

import opensuite.core.Settings;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
