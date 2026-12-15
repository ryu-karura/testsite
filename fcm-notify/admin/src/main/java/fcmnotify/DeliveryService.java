package fcmnotify;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 配信。必ず「取り込み → トピックへの反映 → 配信」の順に行う。 */
@Component
public class DeliveryService {
    /** トピック宛の通知は全体で 2,048 バイトまで（FCM の上限）。JSON の枠の分を残す。 */
    public static final int MAX_BYTES = 1800;
    private static final long SYNC_TIMEOUT_MS = 60_000;

    private final Settings s;
    private final SyncService sync;
    private final Fcm fcm;
    private final Store store;

    public DeliveryService(Settings s, SyncService sync, Fcm fcm, Store store) {
        this.s = s;
        this.sync = sync;
        this.fcm = fcm;
        this.store = store;
    }

    /** skipSync は、取り込みの失敗を知ったうえで管理者が「このまま配信する」を選んだとき。 */
    public synchronized Map<String, Object> deliver(String topicId, String title, String body, boolean skipSync) {
        Topic topic = s.topics.get(topicId);
        if (topic == null) {
            throw new ApiError(400, "配信先の種類を選んでください");
        }
        if (title.isEmpty() && body.isEmpty()) {
            throw new ApiError(400, "タイトルか本文を入力してください");
        }
        int bytes = Support.toJson(Map.of("title", title, "body", body)).getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_BYTES) {
            throw new ApiError(400, "文字が多すぎます。タイトルと本文を合わせて、日本語で約 580 文字までにしてください");
        }
        if (!skipSync) {
            try {
                sync.sync(SYNC_TIMEOUT_MS);
            } catch (SyncService.SyncFailed e) {
                throw new ApiError(409, e.getMessage(), "sync_failed");
            }
        }
        int devices = store.count(topicId);
        String status;
        String detail;
        try {
            detail = s.mock() ? null : fcm.send(topicId, title, body);
            status = s.mock() ? "MOCK" : "SENT";
        } catch (Google.HttpError | ConnectException | HttpConnectTimeoutException e) {
            Support.log("[send] 配信に失敗: " + e.getMessage());
            store.addHistory(topic, title, body, devices, "FAILED", e.getMessage());
            throw new ApiError(502, "配信に失敗しました: " + e.getMessage());
        } catch (IOException e) {
            // 依頼が届いた後に切れた可能性があり、送り直すと二重に届くおそれがある
            Support.log("[send] 配信の結果を確認できません: " + e.getMessage());
            store.addHistory(topic, title, body, devices, "UNKNOWN", e.getMessage());
            throw new ApiError(502, "配信の結果を確認できませんでした。届いている可能性があるため、端末で確かめてから送り直してください");
        }
        store.addHistory(topic, title, body, devices, status, detail);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("status", status);
        r.put("topicName", topic.name());
        r.put("devices", devices);
        return r;
    }
}
