package osertsuite.core;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Repeater's tabs as another part of the suite may use them: list them, open one, change what it holds, bring it to the front, press
 * its Send and wait for the answer, or close it. A tab is known by a number that stays its own while tabs are moved or closed.
 * Every method here is called on the event thread; a send ends on a thread of its own.
 */
public interface RepeaterControl {

    /** One tab as it stands. A WebSocket tab has only its number, title, group and whether it is in front. */
    record TabInfo(int id, String title, String group, boolean webSocket, boolean selected, HttpService service, HttpMode mode,
                   HttpMessage request, HttpMessage response, String status, boolean sending, int sends) {}

    /** What became of a send: the history number of the exchange, or, when there was no answer, why. */
    record Sent(boolean answered, int historyId, String status, HttpMessage response, long millis) {}

    /** Every tab in order, those folded away in a group too. */
    List<TabInfo> tabs();

    /** Open a request in a tab of its own and bring it to the front; a null mode leaves the protocol to the tab. Returns its number. */
    int open(HttpService service, HttpMessage request, String title, HttpMode mode);

    /** Change a tab; what is null stays as it is. False when there is no such request tab, or its send is still out. */
    boolean edit(int id, HttpService service, String request, HttpMode mode, String title);

    /** Bring a tab to the front, unfolding its group. False when there is no such tab. */
    boolean select(int id);

    /** Close a tab, as its close mark does. False when there is no such tab, or it is the last one. */
    boolean close(int id);

    /**
     * Press Send in a tab, for that tab alone, on behalf of someone other than the person: the platform logins stored in the settings
     * are not offered to a server that asks for one. Null when there is no such request tab, or its send is still out.
     */
    CompletableFuture<Sent> send(int id);

    /** Press Cancel in a tab whose send is out. False when there is none. */
    boolean cancel(int id);
}
