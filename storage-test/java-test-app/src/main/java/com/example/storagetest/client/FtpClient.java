package com.example.storagetest.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;
import org.apache.commons.net.ftp.FTPSClient;

/** FTP / FTPS（Explicit TLS）。パス "/{bucket}/{key}" が S3 のオブジェクトに対応する。 */
public class FtpClient implements StorageClient {
    private final String host;
    private final int port;
    private final String user;
    private final String pass;
    private final boolean tls;
    private FTPClient ftp;

    public FtpClient(String host, int port, String user, String pass, boolean tls) {
        this.host = host;
        this.port = port;
        this.user = user;
        this.pass = pass;
        this.tls = tls;
    }

    @Override
    public String protocol() {
        return tls ? "ftps" : "ftp";
    }

    @Override
    public void connect() throws IOException {
        if (tls) {
            FTPSClient c = new FTPSClient(false); // false = Explicit (AUTH TLS)
            // ホスト名検証を有効化（証明書の SAN に接続先ホスト名が必要）
            c.setEndpointCheckingEnabled(true);
            ftp = c;
        } else {
            ftp = new FTPClient();
        }
        ftp.setControlEncoding("UTF-8");
        ftp.setConnectTimeout(10_000);
        ftp.connect(host, port);
        check(FTPReply.isPositiveCompletion(ftp.getReplyCode()), "connect");
        check(ftp.login(user, pass), "login");
        if (ftp instanceof FTPSClient c) {
            c.execPBSZ(0);
            c.execPROT("P"); // データチャネルも暗号化
        }
        ftp.enterLocalPassiveMode();
        check(ftp.setFileType(FTP.BINARY_FILE_TYPE), "TYPE I");
    }

    @Override
    public void createBucket(String bucket) throws IOException {
        check(ftp.makeDirectory("/" + bucket), "MKD /" + bucket);
    }

    @Override
    public void createFolder(String bucket, String folderPath) throws IOException {
        StringBuilder p = new StringBuilder("/" + bucket);
        for (String part : folderPath.split("/")) {
            p.append('/').append(part);
            ftp.makeDirectory(p.toString()); // 既存なら失敗してもよい
        }
        check(FTPReply.isPositiveCompletion(ftp.getReplyCode()), "MKD " + p);
    }

    @Override
    public void upload(String bucket, String key, Path local) throws IOException {
        try (InputStream in = Files.newInputStream(local)) {
            check(ftp.storeFile(path(bucket, key), in), "STOR " + key);
        }
    }

    @Override
    public void download(String bucket, String key, Path local) throws IOException {
        try (OutputStream out = Files.newOutputStream(local)) {
            check(ftp.retrieveFile(path(bucket, key), out), "RETR " + key);
        }
    }

    @Override
    public void delete(String bucket, String key) throws IOException {
        check(ftp.deleteFile(path(bucket, key)), "DELE " + key);
    }

    @Override
    public List<String> list(String bucket, String prefix) throws IOException {
        List<String> names = new ArrayList<>();
        FTPFile[] files = ftp.listFiles(path(bucket, prefix));
        check(FTPReply.isPositiveCompletion(ftp.getReplyCode()), "LIST " + prefix);
        for (FTPFile f : files) {
            names.add(f.isDirectory() ? f.getName() + "/" : f.getName());
        }
        return names;
    }

    private static String path(String bucket, String key) {
        return "/" + bucket + "/" + key;
    }

    private void check(boolean ok, String op) throws IOException {
        if (!ok) {
            throw new IOException(op + " failed: " + ftp.getReplyString().trim());
        }
    }

    @Override
    public void close() throws IOException {
        if (ftp != null && ftp.isConnected()) {
            try {
                ftp.logout();
            } finally {
                ftp.disconnect();
            }
        }
    }
}
