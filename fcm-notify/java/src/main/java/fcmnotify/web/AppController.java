package fcmnotify.web;

import com.fasterxml.jackson.core.type.TypeReference;
import fcmnotify.ApiError;
import fcmnotify.Mailer;
import fcmnotify.Push;
import fcmnotify.Settings;
import fcmnotify.Support;
import fcmnotify.auth.BasicAuth;
import fcmnotify.auth.OtpPasskeyAuth;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UrlPathHelper;

/** 全ルート。PHP / Python 版と同じ API（docs/fcm-notify/01-api.md）。コンテキストパス配下でも動く。 */
@RestController
public class AppController {
    private static final String FIREBASE_SDK = "https://www.gstatic.com/firebasejs/11.0.2";
    private static final int HISTORY_MAX = 100;
    private static final MediaType JS = MediaType.parseMediaType("application/javascript; charset=utf-8");
    private static final Map<String, MediaType> TYPES = Map.of(
            "html", MediaType.parseMediaType("text/html; charset=utf-8"),
            "js", JS,
            "css", MediaType.parseMediaType("text/css; charset=utf-8"));

    private final Settings s;
    private final Push push;
    private final BasicAuth basic;
    private final OtpPasskeyAuth otp;
    private final boolean subscribeEnabled;
    private final LinkedList<Map<String, Object>> history = new LinkedList<>();
    /** クラスパスの frontend/ にあるファイルだけを配信する（パス → 中身）。 */
    private final Map<String, byte[]> files = new HashMap<>();

    public AppController(Settings s, Push push) throws IOException {
        this.s = s;
        this.push = push;
        if (s.isPublic()) {
            // 利用者用の入口ではログインを扱わない
            this.basic = null;
            this.otp = null;
        } else if (!s.adminPass.isEmpty()) {
            this.basic = new BasicAuth(s.adminUser, s.adminPass);
            this.otp = null;
        } else {
            this.basic = null;
            this.otp = new OtpPasskeyAuth(s, Mailer.fromUrl(s.smtpUrl, false));
        }
        this.subscribeEnabled = push.enabled() && s.firebaseWebConfig != null && !s.vapidKey.isEmpty();
        loadFrontend();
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

    @EventListener(ApplicationReadyEvent.class)
    public void startup() {
        if (otp != null && !s.isPublic()) {
            otp.onStart();
        }
        Support.log("started (backend: java, mode: " + s.mode + ", FCM: " + push.mode() + ", topic: " + s.fcmTopic + ", auth: "
                + (s.isPublic() ? "-" : otp != null ? OtpPasskeyAuth.MODE : BasicAuth.MODE) + ")");
    }

    // ---------- 公開: 受信ページ ----------
    @GetMapping("/config.js")
    public ResponseEntity<String> configJs() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("subscribeEnabled", subscribeEnabled);
        cfg.put("firebase", subscribeEnabled ? s.firebaseWebConfig : null);
        cfg.put("vapidKey", subscribeEnabled ? s.vapidKey : null);
        return ResponseEntity.ok().contentType(JS).body("window.APP_CONFIG = " + Support.toJson(cfg) + ";");
    }

    @GetMapping("/firebase-messaging-sw.js")
    public ResponseEntity<String> messagingSw() {
        if (!subscribeEnabled) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().contentType(JS).body(
                "importScripts('" + FIREBASE_SDK + "/firebase-app-compat.js');\n"
                        + "importScripts('" + FIREBASE_SDK + "/firebase-messaging-compat.js');\n"
                        + "firebase.initializeApp(" + Support.toJson(s.firebaseWebConfig) + ");\nfirebase.messaging();\n");
    }

    @PostMapping("/api/subscribe")
    public ResponseEntity<String> subscribe(@RequestBody(required = false) String raw) {
        if (!subscribeEnabled) {
            throw new ApiError(404, "subscribe disabled");
        }
        Object token = body(raw).get("token");
        if (!(token instanceof String t) || t.isEmpty()) {
            throw new ApiError(400, "token is required");
        }
        try {
            return json(push.subscribe(t));
        } catch (Exception e) {
            throw new ApiError(502, "購読に失敗しました: " + e.getMessage());
        }
    }

    // ---------- 公開: ログイン ----------
    @GetMapping("/auth/info")
    public ResponseEntity<String> authInfo(HttpServletRequest req) {
        if (otp == null) {
            return json(Map.of("mode", BasicAuth.MODE));
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("mode", OtpPasskeyAuth.MODE);
        r.put("loggedIn", currentSession(req) != null);
        r.put("hasPasskeys", !otp.passkeys().isEmpty());
        r.put("mailTo", s.recipient.isEmpty() ? null : Support.maskEmail(s.recipient));
        r.put("mailEnabled", otp.mailEnabled());
        return json(r);
    }

    @PostMapping("/auth/otp/send")
    public ResponseEntity<String> otpSend(HttpServletRequest req) {
        return json(otp().resendOtp(req.getContextPath()));
    }

    @PostMapping("/auth/otp/verify")
    public ResponseEntity<String> otpVerify(HttpServletRequest req, @RequestBody(required = false) String raw) {
        OtpPasskeyAuth a = otp();
        a.verifyOtp(String.valueOf(body(raw).getOrDefault("code", "")));
        return withSession(req, json(Map.of("ok", true, "sessionMinutes", 15)),
                a.makeSession("otp", OtpPasskeyAuth.OTP_SESSION_TTL_MS, null), OtpPasskeyAuth.OTP_SESSION_TTL_MS / 1000);
    }

    @PostMapping("/auth/passkey/login/options")
    public ResponseEntity<String> loginOptions() throws IOException {
        return json(otp().authenticationOptions());
    }

    @PostMapping("/auth/passkey/login/verify")
    public ResponseEntity<String> loginVerify(HttpServletRequest req, @RequestBody(required = false) String raw) {
        OtpPasskeyAuth a = otp();
        Map<String, Object> b = body(raw);
        Map<String, Object> pk = a.authenticate(b.get("challengeId"), b.get("response"));
        return withSession(req, json(Map.of("ok", true)),
                a.makeSession("passkey", OtpPasskeyAuth.PASSKEY_SESSION_TTL_MS, (String) pk.get("id")),
                OtpPasskeyAuth.PASSKEY_SESSION_TTL_MS / 1000);
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<String> logout(HttpServletRequest req) {
        return withSession(req, json(Map.of("ok", true)), "", 0);
    }

    // ---------- 要ログイン: API ----------
    @GetMapping("/api/status")
    public ResponseEntity<String> status(HttpServletRequest req) {
        requireAdmin(req);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("backend", "java");
        r.put("fcmMode", push.mode());
        r.put("topic", s.fcmTopic);
        r.put("subscribeEnabled", subscribeEnabled);
        r.put("authMode", otp != null ? OtpPasskeyAuth.MODE : BasicAuth.MODE);
        return json(r);
    }

    @GetMapping("/api/history")
    public ResponseEntity<String> history(HttpServletRequest req) {
        requireAdmin(req);
        synchronized (history) {
            return json(new ArrayList<>(history));
        }
    }

    @PostMapping("/api/notify")
    public ResponseEntity<String> notify(HttpServletRequest req, @RequestBody(required = false) String raw) {
        requireAdmin(req);
        Map<String, Object> b = body(raw);
        String title = b.get("title") == null ? "" : String.valueOf(b.get("title")).strip();
        String text = b.get("body") == null ? "" : String.valueOf(b.get("body")).strip();
        if (title.isEmpty() && text.isEmpty()) {
            throw new ApiError(400, "通知タイトルか本文を入力してください");
        }
        if (title.codePointCount(0, title.length()) > 100 || text.codePointCount(0, text.length()) > 1000) {
            throw new ApiError(400, "タイトルは 100 文字、本文は 1000 文字までです");
        }
        Map<String, Object> result;
        try {
            result = push.send(title, text);
        } catch (Exception e) {
            Support.log("FCM 送信に失敗: " + e.getMessage());
            throw new ApiError(502, "FCM 送信に失敗しました: " + e.getMessage());
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("at", Support.iso(Support.nowMs()));
        entry.put("title", title);
        entry.put("body", text);
        entry.put("push", result);
        synchronized (history) {
            history.addFirst(entry);
            while (history.size() > HISTORY_MAX) {
                history.removeLast();
            }
        }
        return json(entry);
    }

    @GetMapping("/auth/session")
    public ResponseEntity<String> session(HttpServletRequest req) {
        Map<String, Object> sess = requireAdmin(req);
        OtpPasskeyAuth a = otp();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> p : a.passkeys()) {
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
        return json(otp().registrationOptions());
    }

    @PostMapping("/auth/passkey/register/verify")
    public ResponseEntity<String> registerVerify(HttpServletRequest req, @RequestBody(required = false) String raw) {
        requireAdmin(req);
        OtpPasskeyAuth a = otp();
        Map<String, Object> b = body(raw);
        Object name = b.get("name");
        Map<String, Object> pk = a.register(b.get("challengeId"), b.get("response"), name == null ? "" : String.valueOf(name));
        return withSession(req, json(Map.of("ok", true, "id", pk.get("id"))),
                a.makeSession("passkey", OtpPasskeyAuth.PASSKEY_SESSION_TTL_MS, (String) pk.get("id")),
                OtpPasskeyAuth.PASSKEY_SESSION_TTL_MS / 1000);
    }

    @DeleteMapping("/auth/passkeys/{id}")
    public ResponseEntity<String> deletePasskey(HttpServletRequest req, @PathVariable String id) {
        requireAdmin(req);
        return json(Map.of("deleted", otp().deletePasskey(id)));
    }

    // ---------- 静的ファイル（他のルートに当たらない GET） ----------
    @GetMapping("/**")
    public ResponseEntity<byte[]> staticFile(HttpServletRequest req) {
        String rel = new UrlPathHelper().getPathWithinApplication(req).replaceFirst("^/+", "");
        if (s.isPublic()) {
            // 利用者用: 受信ページだけ（入口の URL を開くと受信ページ）
            String pub = "public/" + (rel.isEmpty() ? "subscribe.html" : rel);
            if (files.containsKey(pub)) {
                return file(pub);
            }
            throw new ApiError(404, "not found");
        }
        // 管理者用: ログイン画面とその部品はログインなしで返す。それ以外はログインが必要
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

    private OtpPasskeyAuth otp() {
        if (otp == null) {
            throw new ApiError(404, "not found");
        }
        return otp;
    }

    private Map<String, Object> currentSession(HttpServletRequest req) {
        if (basic != null) {
            return basic.check(req.getHeader(HttpHeaders.AUTHORIZATION)) ? Map.of() : null;
        }
        String sid = null;
        if (req.getCookies() != null) {
            for (Cookie c : req.getCookies()) {
                if ("sid".equals(c.getName())) {
                    sid = c.getValue();
                }
            }
        }
        return otp.readSession(sid);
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
        if (basic != null) {
            return ResponseEntity.status(401)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"fcm-notify admin\", charset=\"UTF-8\"")
                    .contentType(MediaType.TEXT_PLAIN).body("Unauthorized");
        }
        String path = new UrlPathHelper().getPathWithinApplication(req);
        if ("GET".equals(req.getMethod()) && !path.startsWith("/api/") && !path.startsWith("/auth/")) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, req.getContextPath() + "/login.html").build();
        }
        return json(Map.of("error", "login required"), 401);
    }

    @ExceptionHandler(ApiError.class)
    public ResponseEntity<String> apiError(ApiError e) {
        return json(Map.of("error", e.getMessage()), e.status());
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
