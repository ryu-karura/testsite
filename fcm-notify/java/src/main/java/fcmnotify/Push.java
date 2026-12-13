package fcmnotify;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.Notification;
import com.google.firebase.messaging.TopicManagementResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** FCM 送信・トピック購読（firebase-admin。サービスアカウント未設定なら MOCK）。 */
@Component
public class Push {
    private final FirebaseMessaging messaging;
    private final String topic;

    public Push(Settings s) throws IOException {
        this.topic = s.fcmTopic;
        if (s.serviceAccountJson == null) {
            this.messaging = null;
            return;
        }
        GoogleCredentials cred = GoogleCredentials.fromStream(
                new ByteArrayInputStream(s.serviceAccountJson.getBytes(StandardCharsets.UTF_8)));
        FirebaseOptions opts = FirebaseOptions.builder().setCredentials(cred).build();
        FirebaseApp app = FirebaseApp.getApps().stream()
                .filter(a -> a.getName().equals("fcm-notify"))
                .findFirst()
                .orElseGet(() -> FirebaseApp.initializeApp(opts, "fcm-notify"));
        this.messaging = FirebaseMessaging.getInstance(app);
    }

    public boolean enabled() {
        return messaging != null;
    }

    public String mode() {
        return enabled() ? "FCM" : "MOCK";
    }

    public Map<String, Object> send(String title, String body) throws Exception {
        Map<String, Object> r = new LinkedHashMap<>();
        if (!enabled()) {
            r.put("mode", "MOCK");
            r.put("id", null);
            return r;
        }
        String id = messaging.send(Message.builder()
                .setTopic(topic)
                .setNotification(Notification.builder().setTitle(title).setBody(body).build())
                .build());
        r.put("mode", "FCM");
        r.put("id", id);
        return r;
    }

    public Map<String, Object> subscribe(String token) throws Exception {
        TopicManagementResponse res = messaging.subscribeToTopic(List.of(token), topic);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("success", res.getSuccessCount() == 1);
        r.put("errors", res.getErrors().stream().map(TopicManagementResponse.Error::getReason).toList());
        return r;
    }
}
