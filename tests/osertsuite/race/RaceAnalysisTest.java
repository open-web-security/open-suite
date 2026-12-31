package osertsuite.race;

import osertsuite.core.Bytes;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** Grouping the answers of a round. */
public final class RaceAnalysisTest {

    private static Outcome outcome(int i, int status, String body) {
        HttpClient.Result r = new HttpClient.Result();
        r.response = new HttpMessage(Bytes.bytes("HTTP/1.1 " + status + " X\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
        return new Outcome(1, i, "tab " + (i + 1), r, null, i + 1, 5);
    }

    private static Outcome failure(int i, String why) {
        return new Outcome(1, i, "tab " + (i + 1), null, why, 0, 0);
    }

    public void run() {
        Harness.suite("race analysis");

        Harness.test("identical answers form one group, the largest first", () -> {
            List<Outcome> os = new ArrayList<>(List.of(outcome(0, 409, "no"), outcome(1, 200, "yes"), outcome(2, 200, "yes"), outcome(3, 200, "yes")));
            List<RaceAnalysis.Group> g = RaceAnalysis.groups(new Round(1, os, false, 1000), Signature.statusLengthBody());
            Expect.equal(g.size(), 2, "two kinds of answer");
            Expect.equal(g.get(0).count(), 3, "three the same");
            Expect.equal(g.get(0).label(), "200, " + os.get(1).result().response.length() + " bytes", "named by status and length");
            Expect.equal(g.get(1).count(), 1, "one different");
        });

        Harness.test("the same status and length with a different body is a different answer", () -> {
            List<Outcome> os = List.of(outcome(0, 200, "aaa"), outcome(1, 200, "bbb"));
            Expect.equal(RaceAnalysis.groups(new Round(1, os, false, 0), Signature.statusLengthBody()).size(), 2, "told apart by body");
        });

        Harness.test("failures group by their message and a custom signature is used", () -> {
            List<Outcome> os = List.of(failure(0, "timeout"), failure(1, "timeout"), failure(2, "failed to connect"), outcome(3, 200, "x"));
            List<RaceAnalysis.Group> g = RaceAnalysis.groups(new Round(1, os, false, -1), Signature.statusLengthBody());
            Expect.equal(g.size(), 3, "timeouts together, the refusal and the answer apart");
            Expect.equal(g.get(0).label(), "timeout", "named by the error");
            Signature byStatus = new Signature() {
                @Override public String key(HttpClient.Result r) { return r != null && r.ok() ? String.valueOf(r.response.statusCode()) : "none"; }
                @Override public String label(HttpClient.Result r) { return key(r); }
            };
            Expect.equal(RaceAnalysis.groups(new Round(1, os, false, -1), byStatus).size(), 2, "the custom rule groups differently");
        });
    }
}
