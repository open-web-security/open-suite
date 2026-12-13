package opensuite.dashboard;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.lang.reflect.Field;
import java.util.List;

/** An API definition in YAML is read as the same endpoints, base address and messages as the JSON form of it. */
public final class ApiDefinitionYamlTest {

    private static final String YAML = "openapi: 3.0.1\nservers:\n  - url: https://api.example.test/v1\npaths:\n"
            + "  /pets:\n    get:\n      summary: List pets\n    post:\n      summary: Add a pet\n  /pets/{id}:\n    delete:\n      summary: Remove\n";
    private static final String JSON = "{\"openapi\":\"3.0.1\",\"servers\":[{\"url\":\"https://api.example.test/v1\"}],\"paths\":{"
            + "\"/pets\":{\"get\":{\"summary\":\"List pets\"},\"post\":{\"summary\":\"Add a pet\"}},\"/pets/{id}\":{\"delete\":{\"summary\":\"Remove\"}}}}";

    private static String status(ApiDefinitionPanel p) throws Exception {
        Field f = ApiDefinitionPanel.class.getDeclaredField("status");
        f.setAccessible(true);
        return ((JLabel) f.get(p)).getText();
    }

    private static ApiDefinitionPanel parsed(String text) throws Exception {
        ApiDefinitionPanel[] p = new ApiDefinitionPanel[1];
        SwingUtilities.invokeAndWait(() -> { p[0] = new ApiDefinitionPanel(); p[0].parse(text, "api.yaml"); });
        return p[0];
    }

    private interface Body { void run() throws Exception; }

    private static void test(String name, Body body) {
        Harness.test(name, () -> {
            try { body.run(); }
            catch (RuntimeException | Error e) { throw e; }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    public void run() {
        Harness.suite("api definition yaml");

        test("a YAML definition gives the endpoints and base address its JSON form gives", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            ApiDefinitionPanel y = parsed(YAML), j = parsed(JSON);
            Expect.equal(y.endpoints(), j.endpoints(), "the same endpoints");
            Expect.equal(y.endpoints().size(), 3, "three of them");
            Expect.equal(y.endpoints().get(0), new ApiDefinitionPanel.Endpoint("GET", "/pets", "List pets"), "the first, with its summary");
            Expect.equal(status(y), status(j).replace("api.yaml", "api.yaml"), "and the same message");
            Expect.isTrue(status(y).contains("(base https://api.example.test/v1)"), "the base address from servers: " + status(y));
        });

        test("Swagger 2 in YAML takes its base address from host, schemes and basePath", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            ApiDefinitionPanel p = parsed("swagger: '2.0'\nhost: shop.example.test\nschemes: [http, https]\nbasePath: /api\npaths:\n  /items:\n    get: {}\n");
            Expect.isTrue(status(p).contains("(base http://shop.example.test/api)"), status(p));
            Expect.equal(p.endpoints().size(), 1, "one endpoint");
        });

        test("a leading comment or document marker does not hide a YAML definition", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            Expect.equal(parsed("# my API\n---\n" + YAML).endpoints().size(), 3, "comment and marker");
            Expect.equal(parsed("\"openapi\": \"3.0.0\"\npaths:\n  /a:\n    get: {}\n").endpoints().size(), 1, "a quoted version key");
        });

        test("a YAML definition that cannot be read says where, and leaves no half-read endpoints", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            ApiDefinitionPanel p = parsed("openapi: 3.0.0\npaths:\n  /a: &anchor\n    get: {}\n");
            Expect.isTrue(status(p).startsWith("Could not parse the definition: line 3"), status(p));
            Expect.isTrue(p.endpoints().isEmpty(), "no endpoints");
        });

        test("text that is neither JSON, YAML with a version key, nor a WSDL is still refused", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            ApiDefinitionPanel p = parsed("just: some\nother: yaml\n");
            Expect.isTrue(status(p).startsWith("Unrecognised definition"), status(p));
            Expect.isTrue(p.endpoints().isEmpty(), "nothing");
        });

        test("OAuth2 client credentials declared in a YAML definition fill in the token address", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            ApiDefinitionPanel p = parsed("openapi: 3.0.0\nservers:\n  - url: https://api.example.test\ncomponents:\n  securitySchemes:\n    oauth:\n      type: oauth2\n      flows:\n"
                    + "        clientCredentials:\n          tokenUrl: /oauth/token\n          scopes:\n            read: Read\npaths:\n  /a:\n    get: {}\n");
            Expect.isTrue(status(p).contains("OAuth2 client credentials"), status(p));
        });
    }
}
