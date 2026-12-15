package fcmnotify;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.auth.oauth2.GoogleCredentials;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** サービスアカウント鍵で認証して Google の API を呼ぶ。 */
@Component
public class Google {
    /** API がエラーを返した。 */
    public static final class HttpError extends IOException {
        public final int status;
        /** FCM のエラー名（UNREGISTERED など）か、共通のエラー名（NOT_FOUND など）。 */
        public final String code;

        HttpError(int status, String code, String message) {
            super("HTTP " + status + " " + code + ": " + message);
            this.status = status;
            this.code = code;
        }
    }

    private final GoogleCredentials credentials;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .proxy(ProxySelector.getDefault())
            .build();

    public Google(Settings s) throws IOException {
        this.credentials = s.mock() ? null : GoogleCredentials
                .fromStream(new ByteArrayInputStream(s.serviceAccountJson.getBytes(StandardCharsets.UTF_8)))
                .createScoped("https://www.googleapis.com/auth/cloud-platform",
                        "https://www.googleapis.com/auth/firebase.messaging",
                        "https://www.googleapis.com/auth/datastore");
    }

    public JsonNode call(String method, String url, Object body) throws IOException {
        credentials.refreshIfExpired();
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + credentials.getAccessToken().getTokenValue());
        if (body == null) {
            req.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            req.header("Content-Type", "application/json; charset=utf-8")
                    .method(method, HttpRequest.BodyPublishers.ofString(Support.toJson(body)));
        }
        HttpResponse<String> res;
        try {
            res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("中断されました", e);
        }
        if (res.statusCode() / 100 == 2) {
            return res.body().isBlank() ? Support.JSON.createObjectNode() : Support.JSON.readTree(res.body());
        }
        throw error(res.statusCode(), res.body());
    }

    private static HttpError error(int status, String body) {
        String code = "";
        String message = "";
        try {
            JsonNode root = Support.JSON.readTree(body);
            // runQuery はエラーも配列で返す
            JsonNode err = (root.isArray() ? root.path(0) : root).path("error");
            code = err.path("status").asText("");
            message = err.path("message").asText("");
            for (JsonNode d : err.path("details")) {
                if (d.path("@type").asText("").endsWith("FcmError") && d.hasNonNull("errorCode")) {
                    code = d.path("errorCode").asText();
                }
            }
        } catch (IOException e) {
            // JSON でない応答
        }
        return new HttpError(status, code, message);
    }
}
