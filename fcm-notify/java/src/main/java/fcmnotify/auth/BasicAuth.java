package fcmnotify.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** ADMIN_PASS が設定されているときの Basic 認証。 */
public final class BasicAuth {
    public static final String MODE = "basic";

    private final byte[] expected;

    public BasicAuth(String user, String password) {
        this.expected = sha256((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    public boolean check(String authorization) {
        byte[] given = new byte[0];
        if (authorization != null && authorization.startsWith("Basic ")) {
            try {
                given = Base64.getDecoder().decode(authorization.substring(6).strip());
            } catch (IllegalArgumentException e) {
                given = new byte[0];
            }
        }
        return MessageDigest.isEqual(expected, sha256(given));
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
