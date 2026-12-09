package opensuite.engine;

import opensuite.spider.Cdp.JsonValue;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

/**
 * The OAuth2 client credentials grant (RFC 6749, 4.4): the client id and
 * secret go to the token endpoint, and a short-lived token comes back.
 */
public final class ClientCredentialsSource implements TokenSource {

    private static final long DEFAULT_SECONDS = 300, LEAST_SECONDS = 60;

    /** Java's own client, not the suite's: the secret must not be written to the suite's history. */
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    private final String tokenUrl, clientId, clientSecret;
    private final List<String> scopes;

    public ClientCredentialsSource(String tokenUrl, String clientId, String clientSecret, List<String> scopes) {
        this.tokenUrl = tokenUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.scopes = List.copyOf(scopes);
    }

    @Override public Token fetch() throws Exception {
        StringBuilder form = new StringBuilder("grant_type=client_credentials");
        if (!scopes.isEmpty()) form.append("&scope=").append(URLEncoder.encode(String.join(" ", scopes), StandardCharsets.UTF_8));
        String basic = Base64.getEncoder().encodeToString((enc(clientId) + ":" + enc(clientSecret)).getBytes(StandardCharsets.UTF_8));
        URI uri;
        try { uri = URI.create(tokenUrl); } catch (IllegalArgumentException e) { throw new Exception("the token URL is not a valid address"); }
        if (uri.getScheme() == null || !uri.getScheme().matches("(?i)https?") || uri.getHost() == null)
            throw new Exception("the token URL must be a full http:// or https:// address");
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .header("Authorization", "Basic " + basic)
                .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                .build();
        HttpResponse<String> answer = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (answer.statusCode() / 100 != 2) throw new Exception("token request failed: HTTP " + answer.statusCode());
        JsonValue json;
        try { json = JsonValue.parse(answer.body()); }
        catch (RuntimeException e) { throw new Exception("token request failed: the answer is not JSON"); }
        JsonValue token = json == null ? null : json.get("access_token");
        if (token == null || !token.isString() || token.asString().isBlank()) throw new Exception("no access_token in the answer");
        JsonValue expires = json.get("expires_in");
        long seconds = expires != null && expires.isNumber() ? expires.asInt() : DEFAULT_SECONDS;
        return new Token(token.asString(), System.currentTimeMillis() + Math.max(seconds, LEAST_SECONDS) * 1000);
    }

    /** RFC 6749, 2.3.1: the id and secret are form-encoded before they are put in the Basic header. */
    private static String enc(String v) { return URLEncoder.encode(v, StandardCharsets.UTF_8); }

    @Override public String describe() { return "OAuth2 client " + clientId; }
}
