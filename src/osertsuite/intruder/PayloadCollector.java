package osertsuite.intruder;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Takes the payloads a generator makes, each once, and says when to stop: at a count, or when what is held
 * would take too much memory. One collector serves a whole {@code generate()} call, so the limits hold for
 * all the values it works on together.
 */
final class PayloadCollector {

    private final Set<String> payloads = new LinkedHashSet<>();
    private final int cap;
    private long charsLeft;

    PayloadCollector(int cap, long maxChars) { this.cap = cap; this.charsLeft = maxChars; }

    /** Keep the payload unless it is already held; false once no more should be made. */
    boolean add(String payload) {
        if (payloads.size() >= cap) return false;
        if (payloads.contains(payload)) return true;
        charsLeft -= payload.length();
        if (charsLeft < 0) return false;
        payloads.add(payload);
        return payloads.size() < cap;
    }

    boolean full() { return payloads.size() >= cap || charsLeft < 0; }

    List<String> payloads() { return new ArrayList<>(payloads); }
}
