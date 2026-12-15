package fcmnotify;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.PreDestroy;
import org.h2.jdbcx.JdbcConnectionPool;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 管理サーバーが持つデータ（DATA_DIR/fcm-notify.mv.db）。
 *
 * <ul>
 *   <li>reg: Firestore から取り込んだ登録内容。1 行が 1 台</li>
 *   <li>sub: 宛先とトピックの組。want はあるべき状態、done は FCM に反映済みの状態。違う行が反映待ち</li>
 *   <li>remote_delete: Firestore から消す予定の登録内容</li>
 * </ul>
 */
@Component
public class Store {
    /** 停止した登録内容を Firestore に残す期間。この間なら、古いバックアップから戻しても停止を取り込み直せる。 */
    public static final long KEEP_STOPPED_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int MAX_TOPICS = 100;

    /** 反映待ちの 1 件。want が true なら登録、false なら解除。 */
    public record Pending(String token, String topic, boolean want) {}

    public record RemoteDelete(String id, String updateTime) {}

    private final Path dir;
    private final JdbcConnectionPool pool;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    public Store(Settings s) throws IOException {
        this.dir = s.dataDir;
        Files.createDirectories(dir);
        this.pool = JdbcConnectionPool.create("jdbc:h2:file:" + dir.resolve("fcm-notify") + ";DB_CLOSE_ON_EXIT=FALSE", "sa", "");
        pool.setMaxConnections(40);
        this.db = new JdbcTemplate(pool);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(pool));
        for (String sql : List.of(
                "create table if not exists meta(k varchar(40) primary key, v varchar(200))",
                "create table if not exists reg(id varchar(100) primary key, token varchar(4096) not null unique, "
                        + "update_time varchar(40) not null, checked_at bigint not null)",
                "create index if not exists reg_checked on reg(checked_at)",
                "create table if not exists sub(token varchar(4096), topic varchar(100), want boolean not null, "
                        + "done boolean not null, primary key(token, topic))",
                "create index if not exists sub_state on sub(want, done)",
                "create table if not exists remote_delete(id varchar(100) primary key, update_time varchar(40), due bigint)",
                "create table if not exists history(id bigint generated always as identity primary key, at bigint not null, "
                        + "topic varchar(100) not null, topic_name varchar(1000) not null, title varchar(1000), "
                        + "body varchar(10000), devices int, status varchar(10) not null, detail varchar(2000))",
                "create index if not exists history_at on history(at)")) {
            db.execute(sql);
        }
        Support.ownerOnly(dir.resolve("fcm-notify.mv.db"));
    }

    @PreDestroy
    public void close() {
        db.execute("shutdown");
        pool.dispose();
    }

    // ---------- 取り込みの位置 ----------
    public String meta(String key) {
        List<String> v = db.queryForList("select v from meta where k = ?", String.class, key);
        return v.isEmpty() ? null : v.get(0);
    }

    public void meta(String key, String value) {
        db.update("merge into meta(k, v) values(?, ?)", key, value);
    }

    // ---------- 登録内容 ----------
    /** Firestore の登録内容を 1 件反映する。 */
    public void apply(Firestore.Doc doc) {
        tx.executeWithoutResult(t -> applyInTx(doc));
    }

    private void applyInTx(Firestore.Doc doc) {
        long now = Support.nowMs();
        List<Map<String, Object>> old = db.queryForList("select token, update_time from reg where id = ?", doc.id());
        if (!old.isEmpty() && doc.updateTime().equals(old.get(0).get("update_time"))) {
            return; // 取り込みの境目で、同じ内容をもう一度読んだ
        }
        db.update("delete from remote_delete where id = ?", doc.id());
        if (!old.isEmpty() && !doc.token().equals(old.get(0).get("token"))) {
            release((String) old.get(0).get("token")); // 宛先が変わった
        }
        Set<String> topics = new LinkedHashSet<>();
        for (String id : doc.topics()) {
            if (topics.size() < MAX_TOPICS && Settings.TOPIC_ID.matcher(id).matches()) {
                topics.add(id);
            }
        }
        if (topics.isEmpty() || doc.token().isEmpty()) {
            db.update("delete from reg where id = ?", doc.id());
            // 同じ宛先を別の番号が使っていなければ解除する
            if (db.queryForObject("select count(*) from reg where token = ?", Integer.class, doc.token()) == 0) {
                release(doc.token());
            }
            queueDelete(doc.id(), doc.updateTime(), now + KEEP_STOPPED_MS);
            return;
        }
        // 同じ端末が別の番号で登録し直した場合は、新しいほうだけを残す
        for (Map<String, Object> r : db.queryForList(
                "select id, update_time from reg where token = ? and id <> ?", doc.token(), doc.id())) {
            db.update("delete from reg where id = ?", r.get("id"));
            queueDelete((String) r.get("id"), (String) r.get("update_time"), now);
        }
        db.update("merge into reg(id, token, update_time, checked_at) values(?, ?, ?, ?)",
                doc.id(), doc.token(), doc.updateTime(), now);
        db.update("update sub set want = false where token = ?", doc.token());
        for (String topic : topics) {
            if (db.update("update sub set want = true where token = ? and topic = ?", doc.token(), topic) == 0) {
                db.update("insert into sub(token, topic, want, done) values(?, ?, true, false)", doc.token(), topic);
            }
        }
        db.update("delete from sub where token = ? and not want and not done", doc.token());
    }

    private void release(String token) {
        db.update("update sub set want = false where token = ?", token);
        db.update("delete from sub where token = ? and not want and not done", token);
    }

    private void queueDelete(String id, String updateTime, long due) {
        db.update("merge into remote_delete(id, update_time, due) values(?, ?, ?)", id, updateTime, due);
    }

    /** 宛先が使えないと分かった端末を外す。Firestore からも消すのは、FCM が無効と答えたときだけ。 */
    public void drop(String token, boolean deleteRemote) {
        tx.executeWithoutResult(t -> {
            if (deleteRemote) {
                for (Map<String, Object> r : db.queryForList("select id, update_time from reg where token = ?", token)) {
                    queueDelete((String) r.get("id"), (String) r.get("update_time"), Support.nowMs());
                }
            }
            db.update("delete from reg where token = ?", token);
            db.update("delete from sub where token = ?", token);
        });
    }

    // ---------- FCM への反映 ----------
    /** 反映待ち。設定にないトピックへの登録は、設定に追加されるまで待つ。 */
    public List<Pending> pending(Set<String> known, int limit) {
        String in = String.join(",", java.util.Collections.nCopies(known.size(), "?"));
        List<Object> args = new java.util.ArrayList<>(known);
        args.add(limit);
        return db.query("select token, topic, want from sub where (want and not done and topic in (" + in + ")) "
                        + "or (not want and done) limit ?",
                (rs, i) -> new Pending(rs.getString(1), rs.getString(2), rs.getBoolean(3)), args.toArray());
    }

    public void applied(Pending p) {
        if (p.want()) {
            db.update("update sub set done = true where token = ? and topic = ?", p.token(), p.topic());
        } else {
            db.update("delete from sub where token = ? and topic = ? and not want", p.token(), p.topic());
        }
    }

    public List<RemoteDelete> dueDeletes(int limit) {
        return db.query("select id, update_time from remote_delete where due <= ? limit ?",
                (rs, i) -> new RemoteDelete(rs.getString(1), rs.getString(2)), Support.nowMs(), limit);
    }

    public void deleted(RemoteDelete d) {
        db.update("delete from remote_delete where id = ? and update_time = ?", d.id(), d.updateTime());
    }

    // ---------- 宛先の確認 ----------
    public List<String> tokensCheckedBefore(long ms, int limit) {
        return db.queryForList("select token from reg where checked_at < ? order by checked_at limit ?", String.class, ms, limit);
    }

    public void checked(String token) {
        db.update("update reg set checked_at = ? where token = ?", Support.nowMs(), token);
    }

    // ---------- 登録端末数 ----------
    public Map<String, Integer> counts() {
        Map<String, Integer> m = new LinkedHashMap<>();
        db.query("select topic, count(*) from sub where want group by topic",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> m.put(rs.getString(1), rs.getInt(2)));
        return m;
    }

    public int count(String topic) {
        return db.queryForObject("select count(*) from sub where want and topic = ?", Integer.class, topic);
    }

    /** 重複を除いた端末の数。 */
    public int total() {
        return db.queryForObject("select count(*) from reg", Integer.class);
    }

    // ---------- 配信履歴 ----------
    public void addHistory(Topic topic, String title, String body, int devices, String status, String detail) {
        db.update("insert into history(at, topic, topic_name, title, body, devices, status, detail) values(?,?,?,?,?,?,?,?)",
                Support.nowMs(), topic.id(), topic.name(), title, body, devices, status,
                detail == null || detail.length() <= 2000 ? detail : detail.substring(0, 2000));
    }

    public List<Map<String, Object>> history(String topic, long beforeId, int limit) {
        String where = topic == null ? "" : " and topic = ?";
        List<Object> args = new java.util.ArrayList<>(List.of(beforeId));
        if (topic != null) {
            args.add(topic);
        }
        args.add(limit);
        return db.query("select * from history where id < ?" + where + " order by id desc limit ?", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("at", Support.iso(rs.getLong("at")));
            m.put("topic", rs.getString("topic"));
            m.put("topicName", rs.getString("topic_name"));
            m.put("title", rs.getString("title"));
            m.put("body", rs.getString("body"));
            m.put("devices", rs.getInt("devices"));
            m.put("status", rs.getString("status"));
            m.put("detail", rs.getString("detail"));
            return m;
        }, args.toArray());
    }

    public int purgeHistory(long beforeMs) {
        return db.update("delete from history where at < ?", beforeMs);
    }

    // ---------- バックアップ ----------
    /** 動かしたまま zip を作る。戻すときは停止して DATA_DIR に展開する。 */
    public void backup(Path zip) throws IOException {
        Files.createDirectories(zip.getParent());
        Path tmp = zip.resolveSibling(zip.getFileName() + ".tmp");
        Files.deleteIfExists(tmp);
        db.execute("backup to '" + tmp.toString().replace("'", "''") + "'");
        Path auth = dir.resolve("auth-state.json");
        if (Files.isRegularFile(auth)) {
            try (FileSystem fs = FileSystems.newFileSystem(URI.create("jar:" + tmp.toUri()), Map.of())) {
                Files.copy(auth, fs.getPath("/auth-state.json"));
            }
        }
        Support.ownerOnly(tmp);
        Files.move(tmp, zip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
