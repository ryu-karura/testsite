package fcmnotify;

import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 設定。値は「環境変数・Java システムプロパティ・Spring の設定 → config.ini」の順に探す。
 *
 * <p>config.ini の場所は FCM_NOTIFY_CONFIG（環境変数またはシステムプロパティ）。PHP / Python 版と同じ形式
 * （[fcm-notify] セクション、KEY="value"）。JSON 値は *_FILE でファイルパスを指定してもよい。
 */
@Component
public class Settings {
    public final String origin;
    public final String rpId;
    public final boolean secureCookie;
    public final Path dataDir;
    public final String adminUser;
    public final String adminPass;
    public final String smtpUrl;
    public final String mailFrom;
    public final String recipient;
    public final String ownerName;
    public final String fcmTopic;
    public final Map<String, Object> firebaseWebConfig;
    public final String serviceAccountJson;
    public final String vapidKey;
    /** 入口の種類。public: 利用者用（受信ページだけ）、admin: 管理者用（管理画面・ログインだけ） */
    public final String mode;

    private final Environment env;
    private final Map<String, String> ini;

    public Settings(Environment env) {
        this.env = env;
        this.ini = readIni(raw("FCM_NOTIFY_CONFIG"));
        URI o = URI.create(get("APP_ORIGIN", "http://localhost:8090"));
        this.origin = o.getScheme() + "://" + o.getRawAuthority();
        this.rpId = o.getHost() == null ? "localhost" : o.getHost();
        this.secureCookie = "https".equals(o.getScheme());
        this.dataDir = Path.of(get("DATA_DIR", "data")).toAbsolutePath();
        this.adminUser = get("ADMIN_USER", "admin");
        this.adminPass = get("ADMIN_PASS", "");
        this.smtpUrl = get("SMTP_URL", "");
        this.mailFrom = get("MAIL_FROM", "fcm-notify <no-reply@localhost>");
        String email = get("ADMIN_EMAIL", "");
        this.recipient = email.isEmpty() ? get("OWNER_EMAIL", "") : email;
        this.ownerName = get("GITHUB_USER", "admin");
        this.fcmTopic = get("FCM_TOPIC", "notify");
        this.serviceAccountJson = jsonText("FCM_SERVICE_ACCOUNT_JSON");
        String web = jsonText("FIREBASE_WEB_CONFIG");
        this.firebaseWebConfig = web == null ? null : parseMap(web);
        this.vapidKey = get("FCM_VAPID_KEY", "");
        this.mode = get("APP_MODE", "public").trim().toLowerCase();
        if (!mode.equals("public") && !mode.equals("admin")) {
            throw new IllegalStateException("APP_MODE は public か admin: " + mode);
        }
    }

    public boolean isPublic() {
        return "public".equals(mode);
    }

    private String raw(String key) {
        String v = env.getProperty(key);
        return v == null || v.isEmpty() ? null : v;
    }

    public String get(String key, String def) {
        String v = raw(key);
        if (v == null) {
            v = ini.getOrDefault(key, "");
        }
        return v.isEmpty() ? def : v;
    }

    private String jsonText(String key) {
        String v = get(key, "");
        if (!v.isEmpty()) {
            return v;
        }
        String file = get(key + "_FILE", "");
        if (file.isEmpty()) {
            return null;
        }
        try {
            return Files.readString(Path.of(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(key + "_FILE を読めません", e);
        }
    }

    private static Map<String, Object> parseMap(String json) {
        try {
            return Support.JSON.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (IOException e) {
            throw new IllegalArgumentException("FIREBASE_WEB_CONFIG が JSON ではありません");
        }
    }

    private static Map<String, String> readIni(String path) {
        Map<String, String> m = new HashMap<>();
        if (path == null || !Files.isRegularFile(Path.of(path))) {
            return m;
        }
        try {
            boolean inSection = false;
            for (String line : Files.readAllLines(Path.of(path), StandardCharsets.UTF_8)) {
                String t = line.strip();
                if (t.isEmpty() || t.startsWith(";") || t.startsWith("#")) {
                    continue;
                }
                if (t.startsWith("[")) {
                    inSection = t.equals("[fcm-notify]");
                    continue;
                }
                int eq = t.indexOf('=');
                if (inSection && eq > 0) {
                    String v = t.substring(eq + 1).strip();
                    if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                        v = v.substring(1, v.length() - 1);
                    }
                    m.put(t.substring(0, eq).strip(), v);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("config.ini を読めません", e);
        }
        return m;
    }
}
