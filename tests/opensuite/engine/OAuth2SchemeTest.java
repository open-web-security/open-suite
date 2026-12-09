package opensuite.engine;

import opensuite.spider.Cdp.JsonValue;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.List;

/** Tests reading the OAuth2 client credentials scheme from an API definition. */
public final class OAuth2SchemeTest {

    private static OAuth2Scheme find(String json) { return OAuth2Scheme.find(JsonValue.parse(json)); }

    public void run() {
        Harness.suite("OAuth2 scheme in a definition");

        Harness.test("finds the OpenAPI 3 client credentials flow", () -> {
            OAuth2Scheme s = find("{\"components\":{\"securitySchemes\":{\"o\":{\"type\":\"oauth2\",\"flows\":{\"clientCredentials\":"
                    + "{\"tokenUrl\":\"https://auth.test/token\",\"scopes\":{\"read\":\"r\",\"write\":\"w\"}}}}}}}");
            Expect.notNull(s, "found");
            Expect.equal(s.tokenUrl(), "https://auth.test/token", "token url");
            Expect.equal(s.scopes(), List.of("read", "write"), "scopes");
        });

        Harness.test("finds the Swagger 2 application flow", () -> {
            OAuth2Scheme s = find("{\"securityDefinitions\":{\"o\":{\"type\":\"oauth2\",\"flow\":\"application\","
                    + "\"tokenUrl\":\"https://auth.test/t\",\"scopes\":{\"x\":\"x\"}}}}");
            Expect.notNull(s, "found");
            Expect.equal(s.tokenUrl(), "https://auth.test/t", "token url");
            Expect.equal(s.scopes(), List.of("x"), "scopes");
        });

        Harness.test("ignores a scheme with only an authorization code flow", () -> {
            Expect.isNull(find("{\"components\":{\"securitySchemes\":{\"o\":{\"type\":\"oauth2\",\"flows\":{\"authorizationCode\":"
                    + "{\"authorizationUrl\":\"https://a/auth\",\"tokenUrl\":\"https://a/t\",\"scopes\":{}}}}}}}"), "not client credentials");
        });

        Harness.test("returns null when there are no security schemes or they are malformed", () -> {
            Expect.isNull(find("{\"paths\":{}}"), "none");
            Expect.isNull(find("{\"components\":{\"securitySchemes\":[1,2]}}"), "array");
            Expect.isNull(find("{\"components\":{\"securitySchemes\":{\"o\":{\"type\":\"oauth2\",\"flows\":{\"clientCredentials\":\"x\"}}}}}"), "flow not an object");
        });

        Harness.test("a relative token URL is made whole from the base URL, and an absolute one is left alone", () -> {
            OAuth2Scheme rel = new OAuth2Scheme("/oauth/token", List.of());
            Expect.equal(rel.resolvedAgainst("https://api.test/v1").tokenUrl(), "https://api.test/oauth/token", "root-relative");
            Expect.equal(new OAuth2Scheme("oauth/token", List.of()).resolvedAgainst("https://api.test/v1").tokenUrl(), "https://api.test/v1/oauth/token", "path-relative");
            Expect.equal(new OAuth2Scheme("https://auth.test/t", List.of()).resolvedAgainst("https://api.test").tokenUrl(), "https://auth.test/t", "absolute");
            Expect.equal(rel.resolvedAgainst("").tokenUrl(), "/oauth/token", "no base: unchanged");
        });

        Harness.test("a flow without scopes gives an empty list", () -> {
            OAuth2Scheme s = find("{\"components\":{\"securitySchemes\":{\"o\":{\"type\":\"oauth2\",\"flows\":{\"clientCredentials\":"
                    + "{\"tokenUrl\":\"https://auth.test/token\"}}}}}}");
            Expect.notNull(s, "found");
            Expect.equal(s.scopes(), List.of(), "no scopes");
        });
    }
}
