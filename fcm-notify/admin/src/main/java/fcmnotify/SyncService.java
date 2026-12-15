package fcmnotify;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import javax.annotation.PreDestroy;
import org.springframework.stereotype.Component;

/** 登録内容を Firestore から取り込み、FCM のトピックに反映する。同時に動くのは 1 つだけ。 */
@Component
public class SyncService {
    /** 取り込みか反映が最後まで終わらなかった。 */
    public static final class SyncFailed extends Exception {
        SyncFailed(String message) {
            super(message);
        }
    }

    /**
     * 次の取り込みで読み直す幅。登録内容の時刻（受付時）と、読めるようになる時刻（保存の完了時）は少しずれるため、
     * 境目の変更を取りこぼさないように重ねて読む。
     */
    private static final long OVERLAP_SECONDS = 10;
    private static final int THREADS = 30;
    private static final long CHECK_EVERY_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int CHECKS_PER_RUN = 50;

    private final Settings s;
    private final Firestore firestore;
    private final Fcm fcm;
    private final Store store;
    private final ReentrantLock lock = new ReentrantLock(true);
    private final ExecutorService workers = Executors.newFixedThreadPool(THREADS, r -> {
        Thread t = new Thread(r, "fcm-worker");
        t.setDaemon(true);
        return t;
    });
    private volatile String lastError;

    public SyncService(Settings s, Firestore firestore, Fcm fcm, Store store) {
        this.s = s;
        this.firestore = firestore;
        this.fcm = fcm;
        this.store = store;
        // 別のプロジェクトの鍵に変えると、保存してある宛先がすべて使えない。気づかずに登録内容を消さないよう止める
        String project = store.meta("project");
        if (project != null && !s.mock() && !project.equals(s.projectId)) {
            throw new IllegalStateException("設定 FCM_SERVICE_ACCOUNT_JSON に誤りがあります: DATA_DIR のデータはプロジェクト "
                    + project + " のものですが、サービスアカウント鍵は " + s.projectId + " のものです");
        }
        if (!s.mock()) {
            store.meta("project", s.projectId);
        }
    }

    @PreDestroy
    public void close() {
        workers.shutdownNow();
    }

    public boolean running() {
        return lock.isLocked();
    }

    public String lastError() {
        return lastError;
    }

    /** 最後に取り込みが終わった時刻（ISO 形式）。まだなら null。 */
    public String lastSyncAt() {
        return store.meta("lastSyncAt");
    }

    /** 定期の取り込み。前の回が終わっていなければ何もしない。 */
    public void tick() {
        if (s.mock() || !lock.tryLock()) {
            return;
        }
        try {
            run(Long.MAX_VALUE);
            housekeeping();
        } catch (SyncFailed e) {
            // run がログと画面に残している
        } finally {
            lock.unlock();
        }
    }

    /** 片付けだけを行う（定期の取り込みをしない設定のとき）。 */
    public void housekeep() {
        if (s.mock() || !lock.tryLock()) {
            return;
        }
        try {
            housekeeping();
        } finally {
            lock.unlock();
        }
    }

    /** 取り込みとトピックへの反映を、制限時間の中で最後まで行う。 */
    public void sync(long timeoutMs) throws SyncFailed {
        if (s.mock()) {
            return;
        }
        long deadline = Support.nowMs() + timeoutMs;
        try {
            if (!lock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw new SyncFailed("前の取り込みがまだ終わっていません");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SyncFailed("中断されました");
        }
        try {
            run(deadline);
        } finally {
            lock.unlock();
        }
    }

    private void run(long deadline) throws SyncFailed {
        try {
            pull(deadline);
            push(deadline);
            store.meta("lastSyncAt", Support.iso(Support.nowMs()));
            lastError = null;
        } catch (IOException | RuntimeException e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (!message.equals(lastError)) {
                Support.log("[sync] 取り込みに失敗: " + message);
            }
            lastError = message;
            throw new SyncFailed(message);
        }
    }

    private static String overlap(String time) {
        return Instant.parse(time).minusSeconds(OVERLAP_SECONDS).toString();
    }

    private static void within(long deadline) throws IOException {
        if (Support.nowMs() > deadline) {
            throw new IOException("時間内に終わりませんでした。続きは次の取り込みで行います");
        }
    }

    /** Firestore で前回より後に変わった登録内容を取り込む。 */
    private void pull(long deadline) throws IOException {
        String from = store.meta("cursor");
        Firestore.Doc after = null;
        int n = 0;
        while (true) {
            within(deadline);
            Firestore.Page page = firestore.changes(from, after);
            for (Firestore.Doc d : page.docs()) {
                store.apply(d);
            }
            n += page.docs().size();
            if (page.docs().size() < Firestore.PAGE) {
                if (page.readTime() != null) {
                    store.meta("cursor", overlap(page.readTime()));
                }
                break;
            }
            after = page.docs().get(page.docs().size() - 1);
            store.meta("cursor", overlap(after.updatedAt())); // 途中で止まっても続きから始める
        }
        if (n >= 100) {
            Support.log("[sync] 登録内容を " + n + " 件取り込みました");
        }
    }

    /** 反映待ちを FCM のトピックに登録・解除する。 */
    private void push(long deadline) throws IOException {
        while (true) {
            List<Store.Pending> batch = store.pending(s.topics.keySet(), 1000);
            if (batch.isEmpty()) {
                return;
            }
            AtomicReference<IOException> failure = new AtomicReference<>();
            List<Future<?>> jobs = new ArrayList<>();
            for (Store.Pending p : batch) {
                jobs.add(workers.submit(() -> {
                    if (failure.get() != null) {
                        return;
                    }
                    try {
                        within(deadline);
                        reflect(p);
                    } catch (IOException e) {
                        failure.compareAndSet(null, e);
                    }
                }));
            }
            for (Future<?> f : jobs) {
                try {
                    f.get();
                } catch (Exception e) {
                    throw new IOException("トピックへの反映に失敗しました: " + e.getMessage(), e);
                }
            }
            if (failure.get() != null) {
                throw failure.get();
            }
        }
    }

    private void reflect(Store.Pending p) throws IOException {
        if (p.want()) {
            Fcm.TokenState state = fcm.subscribe(p.token(), p.topic());
            if (state != Fcm.TokenState.VALID) {
                store.drop(p.token(), state == Fcm.TokenState.UNREGISTERED);
                return;
            }
        } else {
            fcm.unsubscribe(p.token(), p.topic());
        }
        store.applied(p);
    }

    /** 急がない処理: 停止した登録内容の片付けと、宛先の確認（30 日で一巡）。 */
    private void housekeeping() {
        try {
            for (Store.RemoteDelete d : store.dueDeletes(100)) {
                firestore.delete(d.id(), d.updateTime());
                store.deleted(d);
            }
            for (String token : store.tokensCheckedBefore(Support.nowMs() - CHECK_EVERY_MS, CHECKS_PER_RUN)) {
                Fcm.TokenState state = fcm.check(token);
                if (state == Fcm.TokenState.VALID) {
                    store.checked(token);
                } else {
                    store.drop(token, state == Fcm.TokenState.UNREGISTERED);
                }
            }
        } catch (IOException e) {
            Support.log("[sync] 片付けを中断（次の回に続ける）: " + e.getMessage());
        }
    }
}
