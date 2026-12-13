package fcmnotify;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 共通の小道具: ログ、base64url、時刻、JSON。 */
public final class Support {
    private static final Logger LOG = LoggerFactory.getLogger("fcm-notify");
    public static final ObjectMapper JSON = new ObjectMapper().disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
    private static final DateTimeFormatter ISO =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private Support() {}

    public static void log(String message) {
        LOG.info(message);
    }

    public static String b64u(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    public static byte[] b64uDecode(String s) {
        return Base64.getUrlDecoder().decode(s);
    }

    public static long nowMs() {
        return System.currentTimeMillis();
    }

    public static String iso(long ms) {
        return ISO.format(Instant.ofEpochMilli(ms));
    }

    public static String maskEmail(String addr) {
        int at = addr.indexOf('@');
        if (at < 0) {
            return addr.substring(0, Math.min(2, addr.length())) + "***";
        }
        return addr.substring(0, Math.min(2, at)) + "***" + addr.substring(at);
    }

    public static String toJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 一時ファイルに書いてから置き換える（書き込み途中で落ちても壊れないように）。 */
    public static void writeAtomic(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
