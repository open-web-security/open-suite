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

        Harness.test("returns null for a definition with no security schemes", () -> {
            Expect.isNull(find("{\"paths\":{}}"), "none");
        });

        Harness.test("returns null for malformed security schemes", () -> {
            Expect.isNull(find("{\"components\":{\"securitySchemes\":[1,2]}}"), "array");
            Expect.isNull(find("{\"components\":{\"securitySchemes\":{\"o\":{\"type\":\"oauth2\",\"flows\":{\"clientCredentials\":\"x\"}}}}}"), "flow not an object");
        });

        Harness.test("a flow without scopes gives an empty list", () -> {
            OAuth2Scheme s = find("{\"components\":{\"securitySchemes\":{\"o\":{\"type\":\"oauth2\",\"flows\":{\"clientCredentials\":"
                    + "{\"tokenUrl\":\"https://auth.test/token\"}}}}}}");
            Expect.notNull(s, "found");
            Expect.equal(s.scopes(), List.of(), "no scopes");
        });
    }
}
