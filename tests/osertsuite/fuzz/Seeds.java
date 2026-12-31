package osertsuite.fuzz;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Valid messages the fuzz targets start from: each kind of framing, and the headers and bodies the parsers look into. */
final class Seeds {
    private Seeds() {}

    static byte[] b(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    static List<byte[]> requests() {
        List<byte[]> r = new ArrayList<>();
        r.add(b("GET /a/b.php?x=1&y=%41%42&z[]=1&z[]=2 HTTP/1.1\r\nHost: example.com:8443\r\nUser-Agent: t\r\nCookie: a=1; b=2; c=\r\nAccept: */*\r\n\r\n"));
        r.add(b("POST /login HTTP/1.1\r\nHost: example.com\r\nContent-Type: application/x-www-form-urlencoded; charset=utf-8\r\nContent-Length: 27\r\n\r\nuser=a%20b&pass=c&token=xyz"));
        r.add(b("POST /api HTTP/1.1\r\nHost: example.com\r\nContent-Type: application/json\r\nContent-Length: 38\r\n\r\n{\"a\":[1,2,{\"b\":\"c\"}],\"d\":{\"e\":null}}"));
        r.add(b("POST /up HTTP/1.1\r\nHost: h\r\nTransfer-Encoding: chunked\r\nTrailer: X\r\n\r\n5\r\nhello\r\n6;ext=1\r\n world\r\n0\r\nX: y\r\n\r\n"));
        r.add(b("POST /m HTTP/1.1\r\nHost: h\r\nContent-Type: multipart/form-data; boundary=BB\r\nContent-Length: 94\r\n\r\n--BB\r\nContent-Disposition: form-data; name=\"f\"; filename=\"a.txt\"\r\n\r\nxyz\r\n--BB--\r\n"));
        r.add(b("GET http://example.com/path?q=1 HTTP/1.1\r\nHost: example.com\r\nProxy-Connection: keep-alive\r\n\r\n"));
        r.add(b("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n"));
        r.add(b("\r\n\r\nGET / HTTP/1.0\r\n\r\n"));
        r.add(b("PUT /x HTTP/1.1\r\nHost: [::1]:8080\r\nContent-Length: 0\r\nExpect: 100-continue\r\nX-Folded: a\r\n b\r\n\r\n"));
        return r;
    }

    static List<byte[]> responses() {
        List<byte[]> r = new ArrayList<>();
        r.add(b("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: 62\r\n\r\n<html><head><title>T</title></head><body><a href=\"/x\">x</a></body>"));
        r.add(b("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Type: application/json\r\n\r\n7\r\n{\"a\":1}\r\n0\r\nT: v\r\n\r\n"));
        r.add(b("HTTP/1.1 301 Moved\r\nLocation: /next\r\nSet-Cookie: a=b; Path=/; HttpOnly; Secure; SameSite=Lax\r\nContent-Length: 0\r\n\r\n"));
        r.add(b("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 204 No Content\r\n\r\n"));
        r.add(b("HTTP/1.0 200 OK\r\nContent-Type: text/plain\r\n\r\nread until the connection closes"));
        r.add(b("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\ndata: one\n\ndata: two\n\n"));
        r.add(b("HTTP/1.1 206 Partial\r\nContent-Range: bytes 0-4/100\r\nContent-Length: 5\r\n\r\nabcde"));
        r.add(b("HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"r\", nonce=\"n\", qop=\"auth\"\r\nContent-Length: 0\r\n\r\n"));
        r.add(b("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: 0\r\n\r\n"));
        return r;
    }

    /** Responses a tool reads for what is in them: pages with links, forms, comments and scripts, and the other texts that carry links. */
    static List<byte[]> pages() {
        List<byte[]> r = new ArrayList<>();
        r.add(page("text/html; charset=utf-8", "<!DOCTYPE html><html><head><title>T</title><!-- a comment --><script src=\"/app.js\"></script>"
            + "<script>var u = \"/api/v1/users\"; // call it\nfetch('/x/y');</script><style>/* css */ a { color: red }</style></head>"
            + "<body onload=\"init()\"><a href=\"/a/b\">a</a> <a href='../up?q=1'>b</a> <a href=http://other.example/z>c</a>"
            + "<form action=\"/login\" method=\"post\"><input type=\"hidden\" name=\"csrf\" value=\"tok\">"
            + "<input name=\"user\"><input type=\"password\" name=\"pass\"><button type=submit>go</button></form>"
            + "<a href=\"javascript:void(0)\">j</a><img src=\"/i.png\"><!-- <a href=\"/hidden\"> --></body></html>"));
        r.add(page("text/html", "<html><form><input type=password><select name=s><option>1</select><textarea name=t>x</textarea></form>"
            + "<form action=/two><input name=a value=b></form><a href=\"/\">"));
        r.add(page("application/javascript", "const a = '/static/app.js'; const b = \"/api/items/1\"; // trailing\n/* block */ x = `/tpl/path`;"));
        r.add(page("application/xml", "<?xml version=\"1.0\"?><urlset><url><loc>http://h/a</loc></url><url><loc>/b</loc></url></urlset>"));
        r.add(page("text/plain", "User-agent: *\nDisallow: /admin/\nAllow: /pub\nSitemap: http://h/sitemap.xml\n"));
        r.add(b("HTTP/1.1 302 Found\r\nLocation: /next/page?x=1\r\nSet-Cookie: s=1; Path=/; Max-Age=0\r\nSet-Cookie: t=2; Domain=.example.com; Secure; HttpOnly; Expires=Thu, 01 Jan 1970 00:00:00 GMT\r\nContent-Length: 0\r\n\r\n"));
        r.add(b("HTTP/1.1 200 OK\r\nSet-Cookie: a=b; Path=/x; SameSite=None; Secure\r\nSet-Cookie: =bad\r\nSet-Cookie: c\r\nSet-Cookie: d=\"quoted; v\"; Domain=example.com\r\n\r\n"));
        return r;
    }

    private static byte[] page(String type, String body) {
        return b("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
    }
}
