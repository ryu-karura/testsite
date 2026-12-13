package fcmnotify.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.yubico.webauthn.AssertionRequest;
import com.yubico.webauthn.AssertionResult;
import com.yubico.webauthn.CredentialRepository;
import com.yubico.webauthn.FinishAssertionOptions;
import com.yubico.webauthn.FinishRegistrationOptions;
import com.yubico.webauthn.RegisteredCredential;
import com.yubico.webauthn.RegistrationResult;
import com.yubico.webauthn.RelyingParty;
import com.yubico.webauthn.StartAssertionOptions;
import com.yubico.webauthn.StartRegistrationOptions;
import com.yubico.webauthn.data.AttestationConveyancePreference;
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria;
import com.yubico.webauthn.data.AuthenticatorTransport;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.PublicKeyCredential;
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions;
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor;
import com.yubico.webauthn.data.RelyingPartyIdentity;
import com.yubico.webauthn.data.ResidentKeyRequirement;
import com.yubico.webauthn.data.UserIdentity;
import com.yubico.webauthn.data.UserVerificationRequirement;
import com.yubico.webauthn.exception.AssertionFailedException;
import com.yubico.webauthn.exception.RegistrationFailedException;
import fcmnotify.ApiError;
import fcmnotify.Mailer;
import fcmnotify.Settings;
import fcmnotify.Support;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * ADMIN_PASS が空のときの認証: メールのワンタイムパスワード → パスキー登録 → パスキーで永続ログイン。
 *
 * <p>Java は 1 プロセスで動くため、OTP・チャレンジはメモリに持つ（再起動で失効）。
 * パスキーと署名鍵は DATA_DIR/auth-state.json に保存する。
 */
public final class OtpPasskeyAuth {
    public static final String MODE = "otp-passkey";
    private static final long MIN_MS = 60_000;
    public static final long OTP_TTL_MS = 15 * MIN_MS;
    public static final long OTP_SESSION_TTL_MS = 15 * MIN_MS;
    public static final long PASSKEY_SESSION_TTL_MS = 400L * 24 * 60 * MIN_MS;
    private static final int OTP_MAX_ATTEMPTS = 5;
    private static final long OTP_RESEND_INTERVAL_MS = 60_000;
    private static final long CHALLENGE_TTL_MS = 5 * MIN_MS;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Settings s;
    private final Mailer mailer;
    private final Path stateFile;
    private final RelyingParty rp;
    private Map<String, Object> state;

    // OTP（メモリのみ）
    private String otpHash;
    private long otpExp;
    private int otpAttempts;
    private long otpLastSentAt;

    private record Pending(Object request, long exp) {}

    private final Map<String, Pending> challenges = new HashMap<>();

    public OtpPasskeyAuth(Settings s, Mailer mailer) {
        this.s = s;
        this.mailer = mailer;
        this.stateFile = s.dataDir.resolve("auth-state.json");
        this.state = loadState();
        this.rp = RelyingParty.builder()
                .identity(RelyingPartyIdentity.builder().id(s.rpId).name("fcm-notify").build())
                .credentialRepository(new Repo())
                .origins(Set.of(s.origin))
                .attestationConveyancePreference(AttestationConveyancePreference.NONE)
                .build();
    }

    // ---------- 保存 ----------
    private Map<String, Object> loadState() {
        try {
            if (Files.isRegularFile(stateFile)) {
                Map<String, Object> st = Support.JSON.readValue(
                        Files.readString(stateFile, StandardCharsets.UTF_8), new TypeReference<>() {});
                if (st.get("sessionSecret") != null) {
                    return st;
                }
            }
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("sessionSecret", Support.b64u(randomBytes(32)));
            st.put("userId", Support.b64u(randomBytes(16)));
            st.put("passkeys", new ArrayList<>());
            Support.writeAtomic(stateFile, Support.toJson(st));
            return st;
        } catch (IOException e) {
            throw new UncheckedIOException("auth-state.json を読み書きできません: " + stateFile, e);
        }
    }

    private void saveState() {
        try {
            Support.writeAtomic(stateFile, Support.toJson(state));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    public synchronized List<Map<String, Object>> passkeys() {
        return (List<Map<String, Object>>) state.get("passkeys");
    }

    private ByteArray userId() {
        return new ByteArray(Support.b64uDecode((String) state.get("userId")));
    }

    public boolean mailEnabled() {
        return mailer != null && !s.recipient.isEmpty();
    }

    // ---------- セッション Cookie ----------
    private String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(((String) state.get("sessionSecret")).getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
            return Support.b64u(mac.doFinal(body.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Cookie の値を作る。 */
    public String makeSession(String kind, long ttlMs, String cred) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", kind);
        payload.put("exp", Support.nowMs() + ttlMs);
        if (cred != null) {
            payload.put("cred", cred);
        }
        String body = Support.b64u(Support.toJson(payload).getBytes(StandardCharsets.UTF_8));
        return body + "." + sign(body);
    }

    public synchronized Map<String, Object> readSession(String raw) {
        if (raw == null || !raw.contains(".")) {
            return null;
        }
        String body = raw.substring(0, raw.indexOf('.'));
        String mac = raw.substring(raw.indexOf('.') + 1);
        if (!MessageDigest.isEqual(sign(body).getBytes(StandardCharsets.US_ASCII), mac.getBytes(StandardCharsets.US_ASCII))) {
            return null;
        }
        Map<String, Object> sess;
        try {
            sess = Support.JSON.readValue(Support.b64uDecode(body), new TypeReference<>() {});
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        if (!(sess.get("exp") instanceof Number exp) || exp.longValue() < Support.nowMs()) {
            return null;
        }
        if ("passkey".equals(sess.get("kind"))
                && passkeys().stream().noneMatch(p -> p.get("id").equals(sess.get("cred")))) {
            return null;
        }
        return sess;
    }

    // ---------- OTP ----------
    private String hashOtp(String code) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest((state.get("sessionSecret") + ":" + code).getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public synchronized Map<String, Object> issueAndSendOtp(String reason, String basePath) {
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        otpHash = hashOtp(code);
        otpExp = Support.nowMs() + OTP_TTL_MS;
        otpAttempts = 0;
        otpLastSentAt = Support.nowMs();
        if (!mailEnabled()) {
            Support.log("[auth] メール未設定（SMTP_URL / 宛先）のため OTP をログにのみ出力: " + code + "（15 分有効, " + reason + "）");
            return Map.of("sent", false);
        }
        String text = String.join("\n",
                s.ownerName + " さん",
                "",
                "管理画面のワンタイムパスワード: " + code,
                "有効期限: 15 分（1 回のみ使用可能）",
                "ログイン: " + s.origin + basePath + "/login.html",
                "",
                "ログイン後にパスキーを登録すると、以降はパスキーでログインできます。",
                "送信理由: " + reason);
        try {
            mailer.send(s.mailFrom, s.recipient, "[fcm-notify] 管理画面のワンタイムパスワード: " + code, text);
        } catch (Exception e) {
            Support.log("[auth] OTP メール送信に失敗: " + e.getClass().getSimpleName() + " " + e.getMessage());
            Support.log("[auth] 送信失敗のため OTP をログに出力: " + code + "（15 分有効, " + reason + "）");
            return Map.of("sent", false);
        }
        Support.log("[auth] OTP をメール送信: " + Support.maskEmail(s.recipient) + "（" + reason + "）");
        return Map.of("sent", true);
    }

    public synchronized Map<String, Object> resendOtp(String basePath) {
        long wait = otpLastSentAt + OTP_RESEND_INTERVAL_MS - Support.nowMs();
        if (wait > 0) {
            throw new ApiError(429, (long) Math.ceil(wait / 1000.0) + " 秒後に再送できます");
        }
        return issueAndSendOtp("ログイン画面から再送", basePath);
    }

    public synchronized void verifyOtp(String code) {
        if (otpHash == null || otpExp < Support.nowMs()) {
            otpHash = null;
            throw new ApiError(401, "OTP が無効です（期限切れ・未発行）。再送してください");
        }
        otpAttempts++;
        if (otpAttempts > OTP_MAX_ATTEMPTS) {
            otpHash = null;
            throw new ApiError(401, "試行回数を超えました。再送してください");
        }
        if (!MessageDigest.isEqual(otpHash.getBytes(StandardCharsets.US_ASCII),
                hashOtp(code.strip()).getBytes(StandardCharsets.US_ASCII))) {
            throw new ApiError(401, "OTP が違います");
        }
        otpHash = null; // 1 回限り
    }

    // ---------- WebAuthn ----------
    private synchronized String putChallenge(Object request) {
        long now = Support.nowMs();
        challenges.values().removeIf(p -> p.exp() < now);
        String id = Support.b64u(randomBytes(16));
        challenges.put(id, new Pending(request, now + CHALLENGE_TTL_MS));
        return id;
    }

    private synchronized <T> T takeChallenge(Object id, Class<T> type) {
        Pending p = id instanceof String k ? challenges.remove(k) : null;
        if (p == null || p.exp() < Support.nowMs() || !type.isInstance(p.request())) {
            throw new ApiError(400, "チャレンジが無効です。やり直してください");
        }
        return type.cast(p.request());
    }

    /** Yubico の credentials.create/get 用 JSON から publicKey の中身だけを取り出す（フロントは SimpleWebAuthn）。 */
    private static Object publicKeyJson(String credentialsJson) throws IOException {
        Map<String, Object> m = Support.JSON.readValue(credentialsJson, new TypeReference<>() {});
        return m.get("publicKey");
    }

    public synchronized Map<String, Object> registrationOptions() throws IOException {
        PublicKeyCredentialCreationOptions req = rp.startRegistration(StartRegistrationOptions.builder()
                .user(UserIdentity.builder().name(s.ownerName).displayName(s.ownerName).id(userId()).build())
                .authenticatorSelection(AuthenticatorSelectionCriteria.builder()
                        .residentKey(ResidentKeyRequirement.REQUIRED)
                        .userVerification(UserVerificationRequirement.PREFERRED)
                        .build())
                .timeout(60_000)
                .build());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("challengeId", putChallenge(req));
        r.put("options", publicKeyJson(req.toCredentialsCreateJson()));
        return r;
    }

    public synchronized Map<String, Object> register(Object challengeId, Object response, String name) {
        PublicKeyCredentialCreationOptions req = takeChallenge(challengeId, PublicKeyCredentialCreationOptions.class);
        RegistrationResult result;
        try {
            result = rp.finishRegistration(FinishRegistrationOptions.builder()
                    .request(req)
                    .response(PublicKeyCredential.parseRegistrationResponseJson(Support.toJson(response)))
                    .build());
        } catch (RegistrationFailedException | IOException | RuntimeException e) {
            throw new ApiError(400, "検証に失敗しました: " + e.getMessage());
        }
        String id = result.getKeyId().getId().getBase64Url();
        if (passkeys().stream().anyMatch(p -> p.get("id").equals(id))) {
            throw new ApiError(400, "このパスキーは登録済みです");
        }
        String trimmed = name == null ? "" : name.strip();
        Map<String, Object> pk = new LinkedHashMap<>();
        pk.put("id", id);
        pk.put("publicKey", result.getPublicKeyCose().getBase64Url());
        pk.put("counter", result.getSignatureCount());
        pk.put("transports", result.getKeyId().getTransports()
                .map(t -> t.stream().map(AuthenticatorTransport::getId).toList()).orElse(List.of()));
        pk.put("name", trimmed.isEmpty() ? "パスキー " + (passkeys().size() + 1)
                : trimmed.substring(0, Math.min(50, trimmed.length())));
        pk.put("createdAt", Support.iso(Support.nowMs()));
        pk.put("lastUsedAt", null);
        passkeys().add(pk);
        saveState();
        return pk;
    }

    public synchronized Map<String, Object> authenticationOptions() throws IOException {
        AssertionRequest req = rp.startAssertion(StartAssertionOptions.builder()
                .userVerification(UserVerificationRequirement.PREFERRED)
                .timeout(60_000)
                .build());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("challengeId", putChallenge(req));
        r.put("options", publicKeyJson(req.toCredentialsGetJson()));
        return r;
    }

    public synchronized Map<String, Object> authenticate(Object challengeId, Object response) {
        AssertionRequest req = takeChallenge(challengeId, AssertionRequest.class);
        Object id = response instanceof Map<?, ?> m ? m.get("id") : null;
        Map<String, Object> pk = passkeys().stream().filter(p -> p.get("id").equals(id)).findFirst()
                .orElseThrow(() -> new ApiError(401, "登録されていないパスキーです"));
        AssertionResult result;
        try {
            result = rp.finishAssertion(FinishAssertionOptions.builder()
                    .request(req)
                    .response(PublicKeyCredential.parseAssertionResponseJson(Support.toJson(response)))
                    .build());
        } catch (AssertionFailedException | IOException | RuntimeException e) {
            throw new ApiError(401, "検証に失敗しました: " + e.getMessage());
        }
        if (!result.isSuccess()) {
            throw new ApiError(401, "検証に失敗しました");
        }
        pk.put("counter", result.getSignatureCount());
        pk.put("lastUsedAt", Support.iso(Support.nowMs()));
        saveState();
        return pk;
    }

    public synchronized int deletePasskey(String id) {
        int before = passkeys().size();
        passkeys().removeIf(p -> p.get("id").equals(id));
        saveState();
        return before - passkeys().size();
    }

    /** 起動時に 1 回呼ぶ。 */
    public void onStart() {
        Support.log("[auth] OTP + パスキー認証（origin: " + s.origin + ", 登録済みパスキー: " + passkeys().size() + "）");
        if (passkeys().isEmpty()) {
            issueAndSendOtp("起動時（パスキー未登録）", "");
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    /** Yubico ライブラリに保存済みパスキーを渡す。ユーザーは所有者 1 人だけ。 */
    private final class Repo implements CredentialRepository {
        private RegisteredCredential toRegistered(Map<String, Object> p) {
            return RegisteredCredential.builder()
                    .credentialId(new ByteArray(Support.b64uDecode((String) p.get("id"))))
                    .userHandle(userId())
                    .publicKeyCose(new ByteArray(Support.b64uDecode((String) p.get("publicKey"))))
                    .signatureCount(((Number) p.get("counter")).longValue())
                    .build();
        }

        private Optional<Map<String, Object>> find(ByteArray credentialId) {
            String id = credentialId.getBase64Url();
            return passkeys().stream().filter(p -> p.get("id").equals(id)).findFirst();
        }

        @Override
        public Set<PublicKeyCredentialDescriptor> getCredentialIdsForUsername(String username) {
            if (!s.ownerName.equals(username)) {
                return Set.of();
            }
            return passkeys().stream()
                    .map(p -> PublicKeyCredentialDescriptor.builder().id(new ByteArray(Support.b64uDecode((String) p.get("id")))).build())
                    .collect(Collectors.toSet());
        }

        @Override
        public Optional<ByteArray> getUserHandleForUsername(String username) {
            return s.ownerName.equals(username) ? Optional.of(userId()) : Optional.empty();
        }

        @Override
        public Optional<String> getUsernameForUserHandle(ByteArray userHandle) {
            return userId().equals(userHandle) ? Optional.of(s.ownerName) : Optional.empty();
        }

        @Override
        public Optional<RegisteredCredential> lookup(ByteArray credentialId, ByteArray userHandle) {
            return userId().equals(userHandle) ? find(credentialId).map(this::toRegistered) : Optional.empty();
        }

        @Override
        public Set<RegisteredCredential> lookupAll(ByteArray credentialId) {
            return find(credentialId).map(this::toRegistered).map(Set::of).orElse(Set.of());
        }
    }
}
