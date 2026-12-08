package opensuite.race;

import opensuite.core.HttpClient;

import java.security.MessageDigest;

/** Decides which answers count as "the same": the key groups them, the label names the group. */
public interface Signature {

    String key(HttpClient.Result result);

    String label(HttpClient.Result result);

    /** Same status, same length and same body; an error is its own group by message. */
    static Signature statusLengthBody() {
        return new Signature() {
            @Override public String key(HttpClient.Result r) {
                if (r == null || !r.ok()) return "error:" + (r == null ? "" : r.error);
                return r.response.statusCode() + "|" + r.response.length() + "|" + digest(r.response.body());
            }
            @Override public String label(HttpClient.Result r) {
                if (r == null || !r.ok()) return r == null || r.error.isEmpty() ? "no answer" : r.error;
                return r.response.statusCode() + ", " + r.response.length() + " bytes";
            }
        };
    }

    private static String digest(byte[] body) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(body);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
