package opensuite.engine;

import opensuite.core.Bytes;
import opensuite.core.HttpClient;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.spider.Cdp.JsonValue;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/**
 * The OAuth2 client credentials grant (RFC 6749, 4.4): the client id and
 * secret go to the token endpoint, and a short-lived token comes back.
 */
public final class ClientCredentialsSource implements TokenSource {

    private static final long DEFAULT_SECONDS = 300, LEAST_SECONDS = 60;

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
        boolean tls = uri.getScheme().equalsIgnoreCase("https");
        String host = uri.getHost().replaceAll("^\\[|\\]$", "");
        HttpService svc = new HttpService(host, uri.getPort() >= 0 ? uri.getPort() : tls ? 443 : 80, tls);
        String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath()) + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        byte[] body = form.toString().getBytes(StandardCharsets.UTF_8);
        HttpMessage request = new HttpMessage(Bytes.bytes("POST " + path + " HTTP/1.1\r\nHost: " + uri.getHost() + (uri.getPort() >= 0 ? ":" + uri.getPort() : "")
                + "\r\nContent-Type: application/x-www-form-urlencoded\r\nAccept: application/json\r\nAuthorization: Basic " + basic
                + "\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n" + form));
        // The suite's own client, so the upstream proxy, the SOCKS proxy, DNS overrides and the TLS settings apply.
        // Nothing here writes to the history, which keeps the secret out of it; no session rule or platform login is offered the request.
        HttpClient.Options options = new HttpClient.Options();
        options.platformAuth = false;
        HttpClient.Result answer = new HttpClient().send(svc, request, options);
        if (!answer.ok()) throw new Exception("token request failed: " + answer.error);
        int status = answer.response.statusCode();
        if (status / 100 != 2) throw new Exception("token request failed: HTTP " + status);
        JsonValue json;
        try { json = JsonValue.parse(answer.response.bodyText()); }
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
