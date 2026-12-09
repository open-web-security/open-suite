package opensuite.engine;

import opensuite.spider.Cdp.JsonValue;

import java.util.ArrayList;
import java.util.List;

/**
 * The OAuth2 client credentials scheme an API definition declares: where to
 * ask for a token and which scopes it names. Read so the scan wizard can fill
 * these in; the user only has to add the client id and secret.
 */
public record OAuth2Scheme(String tokenUrl, List<String> scopes) {

    /** The first client credentials scheme of an OpenAPI 3 or Swagger 2 definition, or null. */
    public static OAuth2Scheme find(JsonValue root) {
        if (root == null || !root.isObject()) return null;
        JsonValue schemes = child(child(root, "components"), "securitySchemes");
        if (schemes != null) {
            for (String name : schemes.keys()) {
                JsonValue flow = child(child(schemes.get(name), "flows"), "clientCredentials");
                OAuth2Scheme found = of(flow);
                if (found != null && "oauth2".equals(text(schemes.get(name), "type"))) return found;
            }
        }
        JsonValue old = child(root, "securityDefinitions");
        if (old != null) {
            for (String name : old.keys()) {
                JsonValue d = old.get(name);
                if ("oauth2".equals(text(d, "type")) && "application".equals(text(d, "flow"))) {
                    OAuth2Scheme found = of(d);
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    /** The same scheme with a relative token URL (allowed by OpenAPI 3) made whole from the definition's base URL. */
    public OAuth2Scheme resolvedAgainst(String baseUrl) {
        try {
            java.net.URI token = java.net.URI.create(tokenUrl);
            if (token.isAbsolute() || baseUrl == null || baseUrl.isBlank()) return this;
            java.net.URI base = java.net.URI.create(baseUrl.endsWith("/") ? baseUrl : baseUrl + "/");
            return new OAuth2Scheme(base.resolve(tokenUrl).toString(), scopes);
        } catch (IllegalArgumentException e) {
            return this;
        }
    }

    private static OAuth2Scheme of(JsonValue flow) {
        String url = text(flow, "tokenUrl");
        if (url == null || url.isBlank()) return null;
        List<String> scopes = new ArrayList<>();
        JsonValue s = child(flow, "scopes");
        if (s != null) scopes.addAll(s.keys());
        return new OAuth2Scheme(url, List.copyOf(scopes));
    }

    private static JsonValue child(JsonValue v, String key) {
        if (v == null || !v.isObject()) return null;
        JsonValue c = v.get(key);
        return c != null && c.isObject() ? c : null;
    }

    private static String text(JsonValue v, String key) {
        if (v == null || !v.isObject()) return null;
        JsonValue c = v.get(key);
        return c != null && c.isString() ? c.asString() : null;
    }
}
