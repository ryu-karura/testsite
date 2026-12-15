package fcmnotify;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Firestore の登録内容（registrations/{端末の番号}）の読み取りと削除。 */
@Component
public class Firestore {
    public static final String COLLECTION = "registrations";
    public static final int PAGE = 1000;

    /** 登録内容。updatedAt は受信ページが保存した時刻、updateTime は Firestore が付けた版。 */
    public record Doc(String id, String name, String token, List<String> topics, String updatedAt, String updateTime) {}

    /** readTime は読み取った時点の Firestore の時計。 */
    public record Page(List<Doc> docs, String readTime) {}

    private final Google google;
    private final String base;
    private final String documents;

    public Firestore(Settings s, Google google) {
        this.google = google;
        this.documents = "projects/" + s.projectId + "/databases/(default)/documents";
        this.base = s.firestoreUrl + "/v1/";
    }

    /** from 以降に変わった登録内容を古い順に最大 PAGE 件。after があればその続き。from が null なら最初から。 */
    public Page changes(String from, Doc after) throws IOException {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("from", List.of(Map.of("collectionId", COLLECTION)));
        if (from != null) {
            q.put("where", Map.of("fieldFilter", Map.of("field", Map.of("fieldPath", "updatedAt"),
                    "op", "GREATER_THAN_OR_EQUAL", "value", Map.of("timestampValue", from))));
        }
        q.put("orderBy", List.of(
                Map.of("field", Map.of("fieldPath", "updatedAt"), "direction", "ASCENDING"),
                Map.of("field", Map.of("fieldPath", "__name__"), "direction", "ASCENDING")));
        if (after != null) {
            q.put("startAt", Map.of("before", false, "values", List.of(
                    Map.of("timestampValue", after.updatedAt()), Map.of("referenceValue", after.name()))));
        }
        q.put("limit", PAGE);
        JsonNode res = google.call("POST", base + documents + ":runQuery", Map.of("structuredQuery", q));
        List<Doc> docs = new ArrayList<>();
        String readTime = null;
        for (JsonNode row : res) {
            readTime = row.path("readTime").asText(readTime);
            JsonNode d = row.path("document");
            if (d.isMissingNode()) {
                continue;
            }
            JsonNode f = d.path("fields");
            List<String> topics = new ArrayList<>();
            for (JsonNode v : f.path("topics").path("arrayValue").path("values")) {
                topics.add(v.path("stringValue").asText(""));
            }
            String name = d.path("name").asText();
            docs.add(new Doc(name.substring(name.lastIndexOf('/') + 1), name, f.path("token").path("stringValue").asText(""),
                    topics, f.path("updatedAt").path("timestampValue").asText(), d.path("updateTime").asText()));
        }
        return new Page(docs, readTime);
    }

    /** 読んだときから変わっていなければ消す。変わっていれば残す（次の取り込みで読む）。 */
    public void delete(String id, String updateTime) throws IOException {
        Map<String, Object> write = Map.of("delete", documents + "/" + COLLECTION + "/" + id,
                "currentDocument", Map.of("updateTime", updateTime));
        try {
            google.call("POST", base + documents + ":commit", Map.of("writes", List.of(write)));
        } catch (Google.HttpError e) {
            if (!e.code.equals("FAILED_PRECONDITION") && !e.code.equals("NOT_FOUND")) {
                throw e;
            }
        }
    }
}
