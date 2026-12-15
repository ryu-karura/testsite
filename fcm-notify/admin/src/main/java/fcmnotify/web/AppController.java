package fcmnotify.web;

import com.fasterxml.jackson.core.type.TypeReference;
import fcmnotify.ApiError;
import fcmnotify.DeliveryService;
import fcmnotify.Settings;
import fcmnotify.Store;
import fcmnotify.Support;
import fcmnotify.SyncService;
import fcmnotify.Topic;
import fcmnotify.auth.Auth;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UrlPathHelper;

/** 管理画面の API と画面のファイル。Tomcat のコンテキストパス配下でも動く。 */
@RestController
public class AppController {
    private static final int HISTORY_PAGE = 50;
    private static final long DISPLAY_SYNC_TIMEOUT_MS = 10 * 60_000;
    private static final MediaType JS = MediaType.parseMediaType("application/javascript; charset=utf-8");
    private static final Map<String, MediaType> TYPES = Map.of(
            "html", MediaType.parseMediaType("text/html; charset=utf-8"),
            "js", JS,
            "css", MediaType.parseMediaType("text/css; charset=utf-8"));

    private final Settings s;
    private final Auth auth;
    private final SyncService sync;
    private final DeliveryService delivery;
    private final Store store;
    /** クラスパスの frontend/ にあるファイルだけを配信する（パス → 中身）。 */
    private final Map<String, byte[]> files = new HashMap<>();

    public AppController(Settings s, Auth auth, SyncService sync, DeliveryService delivery, Store store) throws IOException {
        this.s = s;
        this.auth = auth;
        this.sync = sync;
        this.delivery = delivery;
        this.store = store;
        loadFrontend();
        Support.log("[start] Firebase: " + (s.mock() ? "MOCK（接続しない。配信は履歴に残すだけ）" : s.projectId)
                + "、トピック: " + s.topics.size() + " 個");
    }

    private void loadFrontend() throws IOException {
        for (Resource r : new PathMatchingResourcePatternResolver().getResources("classpath*:frontend/**")) {
            String url = r.getURL().toString();
            int i = url.lastIndexOf("/frontend/");
            if (i < 0 || url.endsWith("/") || !r.isReadable()) {
                continue;
            }
            try (InputStream in = r.getInputStream()) {
                files.put(url.substring(i + "/frontend/".length()), in.readAllBytes());
            } catch (IOException e) {
                // ディレクトリなど読めないものは飛ばす
            }
        }
    }

    // ---------- 公開: ログイン ----------
    @GetMapping("/auth/info")
    public ResponseEntity<String> authInfo(HttpServletRequest req) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("loggedIn", currentSession(req) != null);
        r.put("firstLogin", auth.firstLogin());
        r.put("otpDelivery", s.otpDelivery);
        r.put("otpMinutes", s.otpMinutes);
        r.put("hasPasskeys", !auth.passkeys().isEmpty());
        return json(r);
    }

    @PostMapping("/auth/otp/issue")
    public ResponseEntity<String> otpIssue() {
        auth.issueOtp();
        return json(Map.of("ok", true));
    }

    @PostMapping("/auth/otp/verify")
    public ResponseEntity<String> otpVerify(HttpServletRequest req, @RequestBody(required = false) String raw) {
        auth.verifyOtp(text(body(raw), "code"));
        return withSession(req, json(Map.of("ok", true)), auth.makeSession("otp", auth.otpTtlMs(), null), auth.otpTtlMs() / 1000);
    }

    @PostMapping("/auth/password")
    public ResponseEntity<String> password(HttpServletRequest req, @RequestBody(required = false) String raw) {
        auth.verifyPassword(text(body(raw), "password"));
        return withSession(req, json(Map.of("ok", true)),
                auth.makeSession("password", Auth.PASSWORD_SESSION_TTL_MS, null), Auth.PASSWORD_SESSION_TTL_MS / 1000);
    }

    @PostMapping("/auth/passkey/login/options")
    public ResponseEntity<String> loginOptions() throws IOException {
        return json(auth.authenticationOptions());
    }

    @PostMapping("/auth/passkey/login/verify")
    public ResponseEntity<String> loginVerify(HttpServletRequest req, @RequestBody(required = false) String raw) {
        Map<String, Object> b = body(raw);
        Map<String, Object> pk = auth.authenticate(b.get("challengeId"), b.get("response"));
        return withSession(req, json(Map.of("ok", true)),
                auth.makeSession("passkey", Auth.PASSKEY_SESSION_TTL_MS, (String) pk.get("id")),
                Auth.PASSKEY_SESSION_TTL_MS / 1000);
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<String> logout(HttpServletRequest req) {
        return withSession(req, json(Map.of("ok", true)), "", 0);
    }

    // ---------- 要ログイン: API ----------
    @GetMapping("/api/status")
    public ResponseEntity<String> status(HttpServletRequest req) {
        requireAdmin(req);
        Map<String, Integer> counts = store.counts();
        List<Map<String, Object>> topics = new ArrayList<>();
        for (Topic t : s.topics.values()) {
            topics.add(Map.of("id", t.id(), "name", t.name(), "devices", counts.getOrDefault(t.id(), 0)));
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("mock", s.mock());
        r.put("topics", topics);
        r.put("totalDevices", store.total());
        r.put("lastSyncAt", sync.lastSyncAt());
        r.put("syncRunning", sync.running());
        r.put("syncError", sync.lastError());
        r.put("maxBytes", DeliveryService.MAX_BYTES);
        return json(r);
    }

    /** 画面の表示時に呼ぶ。終わるまで待たせるので、画面は先に前回の数を出しておく。 */
    @PostMapping("/api/sync")
    public ResponseEntity<String> sync(HttpServletRequest req) {
        requireAdmin(req);
        try {
            sync.sync(DISPLAY_SYNC_TIMEOUT_MS);
        } catch (SyncService.SyncFailed e) {
            throw new ApiError(502, e.getMessage(), "sync_failed");
        }
        return status(req);
    }

    @GetMapping("/api/history")
    public ResponseEntity<String> history(HttpServletRequest req, @RequestParam(required = false) String topic,
            @RequestParam(defaultValue = "9223372036854775807") long before) {
        requireAdmin(req);
        return json(store.history(topic == null || topic.isEmpty() ? null : topic, before, HISTORY_PAGE));
    }

    @PostMapping("/api/notify")
    public ResponseEntity<String> notify(HttpServletRequest req, @RequestBody(required = false) String raw) {
        requireAdmin(req);
        Map<String, Object> b = body(raw);
        return json(delivery.deliver(text(b, "topic"), text(b, "title").strip(), text(b, "body").strip(),
                Boolean.TRUE.equals(b.get("skipSync"))));
    }

    @GetMapping("/auth/session")
    public ResponseEntity<String> session(HttpServletRequest req) {
        Map<String, Object> sess = requireAdmin(req);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> p : auth.passkeys()) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String k : List.of("id", "name", "createdAt", "lastUsedAt")) {
                m.put(k, p.get(k));
            }
            list.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("kind", sess.get("kind"));
        r.put("expiresAt", Support.iso(((Number) sess.get("exp")).longValue()));
        r.put("passkeys", list);
        return json(r);
    }

    @PostMapping("/auth/passkey/register/options")
    public ResponseEntity<String> registerOptions(HttpServletRequest req) throws IOException {
        requireAdmin(req);
        return json(auth.registrationOptions());
    }

    @PostMapping("/auth/passkey/register/verify")
    public ResponseEntity<String> registerVerify(HttpServletRequest req, @RequestBody(required = false) String raw) {
        requireAdmin(req);
        Map<String, Object> b = body(raw);
        Object name = b.get("name");
        Map<String, Object> pk = auth.register(b.get("challengeId"), b.get("response"), name == null ? "" : String.valueOf(name));
        return withSession(req, json(Map.of("ok", true, "id", pk.get("id"))),
                auth.makeSession("passkey", Auth.PASSKEY_SESSION_TTL_MS, (String) pk.get("id")),
                Auth.PASSKEY_SESSION_TTL_MS / 1000);
    }

    @DeleteMapping("/auth/passkeys/{id}")
    public ResponseEntity<String> deletePasskey(HttpServletRequest req, @PathVariable String id) {
        requireAdmin(req);
        return json(Map.of("deleted", auth.deletePasskey(id)));
    }

    // ---------- 静的ファイル（他のルートに当たらない GET） ----------
    @GetMapping("/**")
    public ResponseEntity<byte[]> staticFile(HttpServletRequest req) {
        String rel = new UrlPathHelper().getPathWithinApplication(req).replaceFirst("^/+", "");
        // ログイン画面とその部品はログインなしで返す。それ以外はログインが必要
        if (!rel.isEmpty() && files.containsKey("login/" + rel)) {
            return file("login/" + rel);
        }
        requireAdmin(req);
        String admin = "admin/" + (rel.isEmpty() ? "index.html" : rel);
        if (files.containsKey(admin)) {
            return file(admin);
        }
        throw new ApiError(404, "not found");
    }

    private ResponseEntity<byte[]> file(String key) {
        String ext = key.substring(key.lastIndexOf('.') + 1);
        return ResponseEntity.ok()
                .contentType(TYPES.getOrDefault(ext, MediaType.APPLICATION_OCTET_STREAM))
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .body(files.get(key));
    }

    // ---------- 認証まわり ----------
    private static final class NeedLogin extends RuntimeException {
        NeedLogin() {
            super(null, null, false, false);
        }
    }

    private Map<String, Object> currentSession(HttpServletRequest req) {
        String sid = null;
        if (req.getCookies() != null) {
            for (Cookie c : req.getCookies()) {
                if ("sid".equals(c.getName())) {
                    sid = c.getValue();
                }
            }
        }
        return auth.readSession(sid);
    }

    private Map<String, Object> requireAdmin(HttpServletRequest req) {
        Map<String, Object> sess = currentSession(req);
        if (sess == null) {
            throw new NeedLogin();
        }
        return sess;
    }

    @ExceptionHandler(NeedLogin.class)
    public ResponseEntity<String> needLogin(HttpServletRequest req) {
        String path = new UrlPathHelper().getPathWithinApplication(req);
        if ("GET".equals(req.getMethod()) && !path.startsWith("/api/") && !path.startsWith("/auth/")) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, req.getContextPath() + "/login.html").build();
        }
        return json(Map.of("error", "login required"), 401);
    }

    @ExceptionHandler(ApiError.class)
    public ResponseEntity<String> apiError(ApiError e) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("error", e.getMessage());
        if (e.code() != null) {
            r.put("code", e.code());
        }
        return json(r, e.status());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<String> internalError(Exception e) {
        Support.log("internal error: " + e.getClass().getName() + ": " + e.getMessage());
        return json(Map.of("error", "internal error"), 500);
    }

    private ResponseEntity<String> withSession(HttpServletRequest req, ResponseEntity<String> res, String value, long maxAge) {
        String cookie = "sid=" + value + "; Path=" + req.getContextPath() + "/; HttpOnly; SameSite=Strict; Max-Age=" + maxAge;
        if (s.secureCookie) {
            cookie += "; Secure";
        }
        return ResponseEntity.status(res.getStatusCode()).headers(res.getHeaders())
                .header(HttpHeaders.SET_COOKIE, cookie).body(res.getBody());
    }

    // ---------- 応答の組み立て ----------
    private static String text(Map<String, Object> body, String key) {
        return body.get(key) == null ? "" : String.valueOf(body.get(key));
    }

    private static Map<String, Object> body(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            Object v = Support.JSON.readValue(raw, new TypeReference<Object>() {});
            if (v instanceof Map<?, ?>) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) v;
                return m;
            }
            return Map.of();
        } catch (IOException e) {
            throw new ApiError(400, "JSON の形式が不正です");
        }
    }

    private static ResponseEntity<String> json(Object data) {
        return json(data, 200);
    }

    private static ResponseEntity<String> json(Object data, int status) {
        return ResponseEntity.status(status)
                .contentType(MediaType.parseMediaType("application/json; charset=utf-8"))
                .body(Support.toJson(data));
    }
}
