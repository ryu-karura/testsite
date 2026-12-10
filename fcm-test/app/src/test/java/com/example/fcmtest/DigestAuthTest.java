package com.example.fcmtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** /admin が Digest 認証で保護され、/admin 以外はこのアプリでは一切提供しないことを実 HTTP で確認する。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DigestAuthTest {
    static final String REALM = "fcm-admin";

    @LocalServerPort
    int port;

    final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        Path f = Files.createTempFile("admin-users", ".txt");
        Files.writeString(f, "# test\nadmin:" + REALM + ":" + md5("admin:" + REALM + ":secret-pass") + "\n");
        r.add("admin.users-file", f::toString);
        r.add("admin.digest.key", () -> "test-nonce-key");
    }

    @Test
    void nonAdminPathsAreDenied() throws Exception {
        assertThat(get("/", null).statusCode()).isEqualTo(403);
        assertThat(get("/api/ping", null).statusCode()).isEqualTo(403);
        assertThat(get("/firebase-messaging-sw.js", null).statusCode()).isEqualTo(403);
    }

    @Test
    void adminWithoutCredentialsGetsDigestChallenge() throws Exception {
        HttpResponse<String> res = get("/admin/api/ping", null);
        assertThat(res.statusCode()).isEqualTo(401);
        String h = res.headers().firstValue("WWW-Authenticate").orElseThrow();
        assertThat(h).startsWith("Digest ").contains("realm=\"" + REALM + "\"").contains("qop=\"auth\"");
    }

    @Test
    void adminWithCorrectDigestSucceeds() throws Exception {
        HttpResponse<String> res = digestGet("/admin/api/ping", "admin", "secret-pass");
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("\"user\":\"admin\"");
    }

    @Test
    void adminWithWrongPasswordFails() throws Exception {
        assertThat(digestGet("/admin/api/ping", "admin", "wrong").statusCode()).isEqualTo(401);
    }

    @Test
    void basicAuthIsNotAccepted() throws Exception {
        String basic = "Basic " + java.util.Base64.getEncoder().encodeToString("admin:secret-pass".getBytes());
        assertThat(get("/admin/api/ping", basic).statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> digestGet(String uri, String user, String pass) throws Exception {
        String challenge = get(uri, null).headers().firstValue("WWW-Authenticate").orElseThrow();
        Map<String, String> c = parse(challenge.substring("Digest ".length()));
        String nc = "00000001";
        String cnonce = "0a4f113b";
        String ha1 = md5(user + ":" + c.get("realm") + ":" + pass);
        String ha2 = md5("GET:" + uri);
        String response = md5(ha1 + ":" + c.get("nonce") + ":" + nc + ":" + cnonce + ":auth:" + ha2);
        String auth = String.format(
                "Digest username=\"%s\", realm=\"%s\", nonce=\"%s\", uri=\"%s\", qop=auth, nc=%s, cnonce=\"%s\", response=\"%s\"",
                user, c.get("realm"), c.get("nonce"), uri, nc, cnonce, response);
        return get(uri, auth);
    }

    private HttpResponse<String> get(String path, String authorization) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        if (authorization != null) {
            b.header("Authorization", authorization);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, String> parse(String s) {
        Map<String, String> m = new LinkedHashMap<>();
        Matcher mt = Pattern.compile("(\\w+)=\"?([^\",]*)\"?").matcher(s);
        while (mt.find()) {
            m.put(mt.group(1), mt.group(2));
        }
        return m;
    }

    static String md5(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8)));
    }
}
