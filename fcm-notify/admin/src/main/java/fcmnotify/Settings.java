package fcmnotify;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 設定。値は「環境変数・Java システムプロパティ・Tomcat のコンテキスト Parameter → config.ini」の順に探す。
 *
 * <p>config.ini の場所は FCM_NOTIFY_CONFIG で指定する。誤りがあれば項目名を示して起動を止める。
 */
@Component
public class Settings {
    /** FCM のトピック名に使える文字。 */
    public static final Pattern TOPIC_ID = Pattern.compile("[a-zA-Z0-9_.~%-]{1,100}");

    public final String origin;
    public final String rpId;
    public final boolean secureCookie;
    public final Path dataDir;
    public final String adminPass;
    /** log / file / none */
    public final String otpDelivery;
    public final int otpMinutes;
    public final int adminMax;
    public final int historyDays;
    public final int syncMinutes;
    public final int backupKeep;
    public final Map<String, Topic> topics;
    /** null なら MOCK（Firebase に接続せず、配信は履歴に残すだけ）。 */
    public final String serviceAccountJson;
    public final String projectId;
    public final String fcmUrl;
    public final String firestoreUrl;

    private final Environment env;
    private final Map<String, String> ini;

    public Settings(Environment env) {
        this.env = env;
        this.ini = readIni(raw("FCM_NOTIFY_CONFIG"));
        URI o = originUri(get("APP_ORIGIN", "http://localhost:8091"));
        this.origin = o.getScheme() + "://" + o.getRawAuthority();
        this.rpId = o.getHost();
        this.secureCookie = "https".equals(o.getScheme());
        this.dataDir = Path.of(get("DATA_DIR", "data")).toAbsolutePath();
        this.adminPass = get("ADMIN_PASS", "");
        this.otpDelivery = get("OTP_DELIVERY", "log");
        if (!List.of("log", "file", "none").contains(otpDelivery)) {
            throw error("OTP_DELIVERY", "log / file / none のどれかを指定してください: " + otpDelivery);
        }
        this.otpMinutes = number("OTP_MINUTES", 15, 1);
        this.adminMax = number("ADMIN_MAX", 0, 0);
        this.historyDays = number("HISTORY_DAYS", 365, 0);
        this.syncMinutes = number("SYNC_MINUTES", 1, 0);
        this.backupKeep = number("BACKUP_KEEP", 7, 0);
        this.topics = readTopics(get("TOPICS_FILE", ""));
        this.serviceAccountJson = jsonText("FCM_SERVICE_ACCOUNT_JSON");
        this.projectId = serviceAccountJson == null ? null : projectId(serviceAccountJson);
        // 接続先の変更は自動テスト用
        this.fcmUrl = get("FCM_URL", "https://fcm.googleapis.com");
        this.firestoreUrl = get("FIRESTORE_URL", "https://firestore.googleapis.com");
    }

    public boolean mock() {
        return serviceAccountJson == null;
    }

    private static IllegalStateException error(String key, String message) {
        return new IllegalStateException("設定 " + key + " に誤りがあります: " + message);
    }

    private String raw(String key) {
        String v = env.getProperty(key);
        return v == null || v.isBlank() ? null : v.strip();
    }

    private String get(String key, String def) {
        String v = raw(key);
        if (v == null) {
            v = ini.getOrDefault(key, "");
        }
        return v.isEmpty() ? def : v;
    }

    private int number(String key, int def, int min) {
        String v = get(key, String.valueOf(def));
        try {
            int n = Integer.parseInt(v);
            if (n >= min) {
                return n;
            }
        } catch (NumberFormatException e) {
            // 下でまとめて知らせる
        }
        throw error(key, min + " 以上の整数を指定してください: " + v);
    }

    private static URI originUri(String v) {
        try {
            URI o = URI.create(v);
            if (o.getHost() != null && List.of("http", "https").contains(o.getScheme())) {
                return o;
            }
        } catch (IllegalArgumentException e) {
            // 下でまとめて知らせる
        }
        throw error("APP_ORIGIN", "https://admin.example.com のような形で指定してください: " + v);
    }

    /** JSON の値。KEY に中身を書くか、KEY_FILE にファイルの場所を書く。中身はエラーにも出さない。 */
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
            throw error(key + "_FILE", "ファイルを読めません: " + file);
        }
    }

    private static String projectId(String json) {
        try {
            JsonNode n = Support.JSON.readTree(json);
            if ("service_account".equals(n.path("type").asText()) && !n.path("project_id").asText().isEmpty()) {
                return n.path("project_id").asText();
            }
        } catch (IOException e) {
            // 下でまとめて知らせる（例外には鍵の一部が含まれることがあるため、つながない）
        }
        throw error("FCM_SERVICE_ACCOUNT_JSON", "サービスアカウント鍵の JSON ではありません");
    }

    private static Map<String, Topic> readTopics(String file) {
        if (file.isEmpty()) {
            return Map.of("news", new Topic("news", "お知らせ", ""));
        }
        JsonNode list;
        try {
            list = Support.JSON.readTree(Files.readString(Path.of(file), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw error("TOPICS_FILE", "ファイルを読めないか、JSON の形式が正しくありません: " + file);
        }
        if (!list.isArray() || list.isEmpty()) {
            throw error("TOPICS_FILE", "トピックを 1 つ以上、配列で書いてください: " + file);
        }
        Map<String, Topic> m = new LinkedHashMap<>();
        for (JsonNode n : list) {
            String id = n.path("id").asText("");
            String name = n.path("name").asText("").strip();
            if (!TOPIC_ID.matcher(id).matches()) {
                throw error("TOPICS_FILE", "id（内部キー）に使えるのは英数字と - _ . ~ % で 100 文字までです: " + id);
            }
            if (name.isEmpty()) {
                throw error("TOPICS_FILE", "name（表示名）がありません: " + id);
            }
            if (m.put(id, new Topic(id, name, n.path("description").asText(""))) != null) {
                throw error("TOPICS_FILE", "id（内部キー）が重複しています: " + id);
            }
        }
        if (m.size() > 100) {
            throw error("TOPICS_FILE", "トピックは 100 個までです");
        }
        return java.util.Collections.unmodifiableMap(m);
    }

    private static Map<String, String> readIni(String path) {
        Map<String, String> m = new HashMap<>();
        if (path == null) {
            return m;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(Path.of(path), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw error("FCM_NOTIFY_CONFIG", "ファイルを読めません: " + path);
        }
        for (String line : lines) {
            String t = line.strip();
            int eq = t.indexOf('=');
            if (t.isEmpty() || t.startsWith(";") || t.startsWith("#") || t.startsWith("[") || eq <= 0) {
                continue;
            }
            String v = t.substring(eq + 1).strip();
            if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                v = v.substring(1, v.length() - 1);
            }
            m.put(t.substring(0, eq).strip(), v);
        }
        return m;
    }
}
