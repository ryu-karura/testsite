package fcmnotify;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 定期の処理: 登録内容の取り込み、1 日 1 回のバックアップと古い履歴の削除。 */
@Component
public class Jobs {
    private final Settings s;
    private final SyncService sync;
    private final Store store;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);

    public Jobs(Settings s, SyncService sync, Store store) {
        this.s = s;
        this.sync = sync;
        this.store = store;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (s.syncMinutes > 0) {
            scheduler.scheduleWithFixedDelay(guard(sync::tick), 0, s.syncMinutes, TimeUnit.MINUTES);
        }
        scheduler.scheduleWithFixedDelay(guard(this::daily), 1, 60, TimeUnit.MINUTES);
    }

    @PreDestroy
    public void stop() {
        scheduler.shutdownNow();
    }

    /** 例外が漏れると以後の回が動かなくなるため、ログに残して続ける。 */
    private static Runnable guard(Runnable r) {
        return () -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                Support.log("[jobs] 定期の処理に失敗: " + e);
            }
        };
    }

    void daily() {
        if (s.historyDays > 0) {
            store.purgeHistory(Support.nowMs() - TimeUnit.DAYS.toMillis(s.historyDays));
        }
        if (s.syncMinutes == 0) {
            sync.housekeep();
        }
        if (s.backupKeep == 0) {
            return;
        }
        Path dir = s.dataDir.resolve("backup");
        Path today = dir.resolve("fcm-notify-" + LocalDate.now() + ".zip");
        if (Files.exists(today)) {
            return;
        }
        try {
            store.backup(today);
            List<Path> old;
            try (Stream<Path> files = Files.list(dir)) {
                old = files.filter(f -> f.getFileName().toString().matches("fcm-notify-\\d{4}-\\d\\d-\\d\\d\\.zip")).sorted().toList();
            }
            for (Path f : old.subList(0, Math.max(0, old.size() - s.backupKeep))) {
                Files.delete(f);
            }
            Support.log("[backup] " + today);
        } catch (IOException e) {
            Support.log("[backup] 失敗: " + e);
        }
    }
}
