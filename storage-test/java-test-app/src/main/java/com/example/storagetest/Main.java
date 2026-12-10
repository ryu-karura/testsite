package com.example.storagetest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.example.storagetest.client.FtpClient;
import com.example.storagetest.client.S3HttpsClient;
import com.example.storagetest.client.SftpClient;
import com.example.storagetest.client.StorageClient;
import com.example.storagetest.report.ReportWriter;
import com.example.storagetest.report.Result;
import com.example.storagetest.report.Result.Status;

/**
 * 標準シナリオ: プロトコル毎に
 * 接続 → バケット作成 → フォルダ作成 → アップロード → ダウンロード(SHA-256照合) → 削除
 * を実行し、S3 API を「正」として実体を突き合わせる。最後にプロトコル間の相互運用を確認する。
 */
public final class Main {
    private static final List<Result> RESULTS = new ArrayList<>();

    @FunctionalInterface
    interface Step {
        String run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        String trustStore = env("TRUSTSTORE_PATH", "");
        if (!trustStore.isEmpty()) {
            System.setProperty("javax.net.ssl.trustStore", trustStore);
            System.setProperty("javax.net.ssl.trustStorePassword", env("TRUSTSTORE_PASS", "changeit"));
            System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
        }
        String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        String prefix = env("TEST_BUCKET_PREFIX", "it-");
        boolean keep = Boolean.parseBoolean(env("TEST_KEEP", "false"));
        List<String> protocols = List.of(env("TEST_PROTOCOLS", "https,ftp,ftps,sftp").split(","));
        Path work = Files.createTempDirectory("storage-test");
        Map<String, Path> files = prepareFiles(work, Integer.parseInt(env("TEST_LARGE_MB", "10")));

        // 「正」とする S3 クライアント（実体確認・後片付け用）
        S3HttpsClient oracle = newS3();
        oracle.connect();

        Map<String, String> buckets = new LinkedHashMap<>();
        for (String p : protocols) {
            String bucket = prefix + p.trim() + "-" + ts;
            buckets.put(p.trim(), bucket);
            runScenario(newClient(p.trim()), bucket, files, work, oracle);
        }
        crossProtocol(protocols, buckets, files, work, oracle);

        if (!keep) {
            for (String b : buckets.values()) {
                if (oracle.bucketExists(b)) {
                    oracle.deleteBucketRecursive(b);
                }
            }
        }
        oracle.close();

        ReportWriter.print(RESULTS);
        String out = env("RESULT_DIR", "");
        if (!out.isEmpty()) {
            ReportWriter.writeMarkdown(RESULTS, Path.of(out));
        }
        System.exit(RESULTS.stream().anyMatch(r -> r.status() == Status.NG) ? 1 : 0);
    }

    private static void runScenario(StorageClient c, String bucket, Map<String, Path> files, Path work,
            S3HttpsClient oracle) {
        String p = c.protocol();
        if (!step(p, "01 connect", () -> {
            c.connect();
            return null;
        })) {
            return;
        }
        if (!step(p, "02 create bucket " + bucket, () -> {
            c.createBucket(bucket);
            return oracle.bucketExists(bucket) ? "S3で存在確認" : fail("S3にバケットなし");
        })) {
            // バケット作成できないプロトコルでも以降を試せるよう S3 で作る
            oracle.createBucket(bucket);
        }
        step(p, "03 create folder folder1/sub1 (empty)", () -> {
            c.createFolder(bucket, "folder1/sub1");
            List<String> raw = oracle.rawKeys(bucket);
            List<String> listed = c.list(bucket, "folder1/");
            if (!raw.contains("folder1/sub1/")) {
                return fail("S3にディレクトリマーカーなし raw=" + raw + " list(folder1/)=" + listed);
            }
            return "S3 raw=" + raw;
        });
        for (Map.Entry<String, Path> f : files.entrySet()) {
            String key = "folder1/" + f.getKey();
            step(p, "04 upload " + f.getKey(), () -> {
                c.upload(bucket, key, f.getValue());
                return oracle.rawKeys(bucket).contains(key) ? "S3で即時存在確認" : fail("S3に未反映");
            });
            step(p, "05 download+sha256 " + f.getKey(), () -> {
                Path dl = work.resolve("dl-" + p + "-" + f.getKey());
                c.download(bucket, key, dl);
                return sameHash(f.getValue(), dl);
            });
        }
        step(p, "06 list folder1/", () -> String.valueOf(c.list(bucket, "folder1/")));
        step(p, "07 delete folder1/small.txt", () -> {
            c.delete(bucket, "folder1/small.txt");
            List<String> raw = oracle.rawKeys(bucket);
            return raw.contains("folder1/small.txt") ? fail("S3に残存") : "削除後 S3 raw=" + raw;
        });
        try {
            c.close();
        } catch (Exception ignore) {
            // ignore
        }
    }

    /** 相互運用: 各プロトコルで置いたファイルを S3 で取得、S3 で置いたファイルを各プロトコルで取得。 */
    private static void crossProtocol(List<String> protocols, Map<String, String> buckets, Map<String, Path> files,
            Path work, S3HttpsClient oracle) throws Exception {
        Path src = files.get("binary-1mb.bin");
        for (String p : protocols) {
            p = p.trim();
            if (p.equals("https")) {
                continue;
            }
            String bucket = buckets.get(p);
            String proto = p;
            try (StorageClient c = newClient(p)) {
                if (!step(p, "10 cross: connect", () -> {
                    c.connect();
                    return null;
                })) {
                    continue;
                }
                step(proto, "11 cross: " + proto + " put -> https get", () -> {
                    c.upload(bucket, "cross/from-" + proto + ".bin", src);
                    Path dl = work.resolve("x1-" + proto);
                    oracle.download(bucket, "cross/from-" + proto + ".bin", dl);
                    return sameHash(src, dl);
                });
                step(proto, "12 cross: https put -> " + proto + " get", () -> {
                    oracle.upload(bucket, "cross/from-https.bin", src);
                    Path dl = work.resolve("x2-" + proto);
                    c.download(bucket, "cross/from-https.bin", dl);
                    return sameHash(src, dl);
                });
                step(proto, "13 cross: https folder marker visible", () -> {
                    oracle.createFolder(bucket, "s3made");
                    List<String> l = c.list(bucket, "");
                    return l.contains("s3made/") ? "list=" + l : fail("見えない list=" + l);
                });
            }
        }
    }

    private static boolean step(String proto, String name, Step s) {
        long t0 = System.nanoTime();
        try {
            String detail = s.run();
            RESULTS.add(new Result(proto, name, Status.OK, ms(t0), detail));
            return true;
        } catch (Throwable e) {
            String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
            RESULTS.add(new Result(proto, name, Status.NG, ms(t0), msg));
            return false;
        }
    }

    private static String fail(String msg) {
        throw new IllegalStateException(msg);
    }

    private static long ms(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }

    private static String sameHash(Path a, Path b) throws Exception {
        String ha = sha256(a);
        String hb = sha256(b);
        if (!ha.equals(hb)) {
            fail("SHA-256 不一致 " + ha.substring(0, 12) + " != " + hb.substring(0, 12));
        }
        return "sha256=" + ha.substring(0, 12) + "… size=" + Files.size(b);
    }

    private static String sha256(Path p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(p)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static Map<String, Path> prepareFiles(Path dir, int largeMb) throws Exception {
        Map<String, Path> m = new LinkedHashMap<>();
        Random r = new Random(42);
        m.put("small.txt", Files.writeString(dir.resolve("small.txt"), "hello storage-test\n改行\r\nCRLF\n"));
        byte[] b1 = new byte[1024 * 1024];
        r.nextBytes(b1);
        m.put("binary-1mb.bin", Files.write(dir.resolve("binary-1mb.bin"), b1));
        byte[] bl = new byte[largeMb * 1024 * 1024];
        r.nextBytes(bl);
        m.put("binary-" + largeMb + "mb.bin", Files.write(dir.resolve("large.bin"), bl));
        m.put("日本語 ファイル.txt", Files.writeString(dir.resolve("jp.txt"), "日本語の内容\n"));
        return m;
    }

    private static StorageClient newClient(String protocol) {
        return switch (protocol) {
            case "https" -> newS3();
            case "ftp" -> new FtpClient(env("FTP_HOST", "rustfs"), Integer.parseInt(env("FTP_PORT", "2121")),
                    env("FTP_USER", env("S3_ACCESS_KEY", "")), env("FTP_PASS", env("S3_SECRET_KEY", "")), false);
            case "ftps" -> new FtpClient(env("FTPS_HOST", "rustfs"), Integer.parseInt(env("FTPS_PORT", "2990")),
                    env("FTP_USER", env("S3_ACCESS_KEY", "")), env("FTP_PASS", env("S3_SECRET_KEY", "")), true);
            case "sftp" -> new SftpClient(env("SFTP_HOST", "gw-sftp"), Integer.parseInt(env("SFTP_PORT", "2022")),
                    env("SFTP_USER", ""), env("SFTP_PASS", ""), env("SFTP_HOST_KEY_FINGERPRINT", ""));
            default -> throw new IllegalArgumentException("unknown protocol: " + protocol);
        };
    }

    private static S3HttpsClient newS3() {
        return new S3HttpsClient(env("S3_ENDPOINT", "https://rustfs:9000"), env("S3_REGION", "us-east-1"),
                env("S3_ACCESS_KEY", ""), env("S3_SECRET_KEY", ""));
    }

    private static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.isEmpty() ? def : v;
    }
}
