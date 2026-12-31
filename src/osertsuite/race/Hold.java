package osertsuite.race;

import osertsuite.core.RequestWriter;
import osertsuite.core.StartGate;

/** What one request of a run is given so that it waits for the others: either part may be null. */
public record Hold(RequestWriter writer, StartGate gate) {
    public static final Hold NONE = new Hold(null, null);
}
