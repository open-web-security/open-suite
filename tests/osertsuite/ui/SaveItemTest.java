package osertsuite.ui;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** Save item from a message editor writes an item file, as Save selected items does: not the bare bytes of the two messages. */
public final class SaveItemTest {

    private static HttpMessage message(String s) { return new HttpMessage(s.getBytes(StandardCharsets.ISO_8859_1)); }

    public void run() {
        Harness.suite("Save item");

        Harness.test("a request and its response are saved as one item, with the address, method, status and both messages whole", () -> {
            HttpService service = HttpService.of("127.0.0.1", 31142, false);
            HttpMessage req = message("POST /api/v1/payments/search HTTP/1.1\r\nHost: 127.0.0.1:31142\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 18\r\n\r\n{\"reference\": \"x\"}");
            HttpMessage resp = message("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: 16\r\n\r\n{\"payments\": []}");
            LogEntry item = MessageEditor.asItem(service, req, resp);
            Expect.isTrue(item != null, "there is an item to save");
            String xml = osertsuite.report.Export.itemsXml(List.of(item), false);
            Expect.isTrue(xml.startsWith("<?xml version=\"1.1\"?>"), "an XML file");
            Expect.isTrue(xml.contains("<!ELEMENT item (time, url, host, port, protocol, method, path, extension, request, status, responselength, mimetype, response, comment)>"), "with the item's layout declared");
            Expect.isTrue(xml.contains("<url><![CDATA[http://127.0.0.1:31142/api/v1/payments/search]]></url>"), "the address: " + xml);
            Expect.isTrue(xml.contains(">127.0.0.1</host>") && xml.contains("<port>31142</port>") && xml.contains("<protocol>http</protocol>"), "host, port and protocol");
            Expect.isTrue(xml.contains("<method><![CDATA[POST]]></method>") && xml.contains("<path><![CDATA[/api/v1/payments/search]]></path>"), "method and path");
            Expect.isTrue(xml.contains("<status>200</status>"), "the status");
            Expect.isTrue(xml.contains("<request base64=\"false\"><![CDATA[POST /api/v1/payments/search HTTP/1.1") && xml.contains("{\"reference\": \"x\"}]]></request>"), "the request, body and all");
            Expect.isTrue(xml.contains("<response base64=\"false\"><![CDATA[HTTP/1.1 200 OK") && xml.contains("{\"payments\": []}]]></response>"), "the response, body and all");
            String packed = osertsuite.report.Export.itemsXml(List.of(item), true);
            Expect.isTrue(packed.startsWith("<?xml version=\"1.0\"?>\n<!DOCTYPE items ["), "encoded, the file is XML 1.0 and needs no note about its bytes");
            Expect.isTrue(xml.startsWith("<?xml version=\"1.1\"?>\n<!-- NOTE:"), "as they are, it is XML 1.1 and says why");
            Expect.isTrue(packed.contains("<response base64=\"true\"><![CDATA[" + java.util.Base64.getEncoder().encodeToString(resp.raw()) + "]]></response>"), "the response encoded too");
            Expect.isTrue(packed.contains("<request base64=\"true\"><![CDATA[" + java.util.Base64.getEncoder().encodeToString(req.raw()) + "]]></request>"), "or Base64-encoded when asked");
        });

        Harness.test("a request with no response yet is still an item; a message with no server or no request is not", () -> {
            HttpService service = HttpService.of("example.test", 443, true);
            HttpMessage req = message("GET /a?b=1 HTTP/1.1\r\nHost: example.test\r\n\r\n");
            LogEntry alone = MessageEditor.asItem(service, req, null);
            Expect.isTrue(alone != null, "a request alone");
            String xml = osertsuite.report.Export.itemsXml(List.of(alone), false);
            Expect.isTrue(xml.contains("<url><![CDATA[https://example.test/a?b=1]]></url>") && xml.contains("<response base64=\"false\"><![CDATA[]]></response>"), "with an empty response: " + xml);
            Expect.isTrue(MessageEditor.asItem(null, req, null) == null, "no server: no address to write");
            Expect.isTrue(MessageEditor.asItem(service, null, message("HTTP/1.1 200 OK\r\n\r\n")) == null, "a response alone");
            Expect.isTrue(MessageEditor.asItem(service, message(""), null) == null, "an empty request");
        });
    }
}
