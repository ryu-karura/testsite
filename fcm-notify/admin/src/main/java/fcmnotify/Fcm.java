package fcmnotify;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.stereotype.Component;

/** FCM の API（HTTP v1）: トピックへの登録・解除、宛先の確認、配信。 */
@Component
public class Fcm {
    /** 端末の宛先の状態。 */
    public enum TokenState { VALID, UNREGISTERED, MALFORMED }

    private final Google google;
    private final String base;

    public Fcm(Settings s, Google google) {
        this.google = google;
        this.base = s.fcmUrl + "/v1/projects/" + s.projectId;
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String subscriptions(String token) {
        return base + "/registrations/" + enc(token) + "/topicSubscriptions";
    }

    /** 宛先に問題があれば VALID 以外を返す。通信の失敗や設定の誤りは例外にする。 */
    public TokenState subscribe(String token, String topic) throws IOException {
        try {
            google.call("POST", subscriptions(token) + "?topicName=" + enc(topic), Map.of());
            return TokenState.VALID;
        } catch (Google.HttpError e) {
            if (e.status == 409) {
                return TokenState.VALID; // 登録済み
            }
            if (e.status != 404 && e.status != 400 && e.status != 403) {
                throw e;
            }
            // どれも、宛先の問題でもこちらの設定の誤りでも返りうる。宛先だけを確かめ直して判断する
            // （使えない宛先が 1 件あるだけで、取り込み全体が止まらないようにする）
            TokenState state = check(token);
            if (state == TokenState.VALID) {
                throw e;
            }
            return state;
        }
    }

    public void unsubscribe(String token, String topic) throws IOException {
        try {
            google.call("DELETE", subscriptions(token) + "/" + enc(topic), null);
        } catch (Google.HttpError e) {
            if (e.status == 403 && check(token) != TokenState.VALID) {
                return; // 別のプロジェクトの宛先
            }
            if (e.status != 404 && e.status != 400) {
                throw e;
            }
            // 登録がない、または宛先が無効。どちらも解除済みと同じ
        }
    }

    /** 実際には送らない「テスト送信」で、宛先が有効かを確かめる。 */
    public TokenState check(String token) throws IOException {
        try {
            google.call("POST", base + "/messages:send", Map.of("validate_only", true,
                    "message", Map.of("token", token, "notification", Map.of("title", "check"))));
            return TokenState.VALID;
        } catch (Google.HttpError e) {
            return switch (e.code) {
                case "UNREGISTERED" -> TokenState.UNREGISTERED;
                // 別のプロジェクトの宛先も、ここでは使えない
                case "INVALID_ARGUMENT", "SENDER_ID_MISMATCH" -> TokenState.MALFORMED;
                default -> throw e;
            };
        }
    }

    /** トピック宛に 1 回送る。戻り値は FCM のメッセージ名。 */
    public String send(String topic, String title, String body) throws IOException {
        return google.call("POST", base + "/messages:send",
                Map.of("message", Map.of("topic", topic, "notification", Map.of("title", title, "body", body))))
                .path("name").asText("");
    }
}
