package com.example.storagetest.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.sftp.client.SftpClient.DirEntry;
import org.apache.sshd.sftp.client.SftpClientFactory;
import org.apache.sshd.sftp.common.SftpException;

/** SFTP（Apache MINA SSHD）。ホスト鍵は SHA256 フィンガープリントで検証する。 */
public class SftpClient implements StorageClient {
    private final String host;
    private final int port;
    private final String user;
    private final String pass;
    private final String expectedFingerprint;
    private SshClient ssh;
    private ClientSession session;
    private org.apache.sshd.sftp.client.SftpClient sftp;

    public SftpClient(String host, int port, String user, String pass, String expectedFingerprint) {
        this.host = host;
        this.port = port;
        this.user = user;
        this.pass = pass;
        this.expectedFingerprint = expectedFingerprint;
    }

    @Override
    public String protocol() {
        return "sftp";
    }

    @Override
    public void connect() throws IOException {
        ssh = SshClient.setUpDefaultClient();
        ssh.setServerKeyVerifier((clientSession, remoteAddress, serverKey) -> {
            String actual = KeyUtils.getFingerPrint(serverKey);
            if (expectedFingerprint == null || expectedFingerprint.isBlank()) {
                System.err.println("[sftp] SFTP_HOST_KEY_FINGERPRINT 未設定のため接続拒否。サーバ鍵: " + actual);
                return false;
            }
            boolean ok = expectedFingerprint.equals(actual);
            if (!ok) {
                System.err.println("[sftp] ホスト鍵不一致 expected=" + expectedFingerprint + " actual=" + actual);
            }
            return ok;
        });
        ssh.start();
        session = ssh.connect(user, host, port).verify(Duration.ofSeconds(10)).getSession();
        session.addPasswordIdentity(pass);
        session.auth().verify(Duration.ofSeconds(10));
        sftp = SftpClientFactory.instance().createSftpClient(session);
    }

    @Override
    public void createBucket(String bucket) throws IOException {
        sftp.mkdir("/" + bucket);
    }

    @Override
    public void createFolder(String bucket, String folderPath) throws IOException {
        StringBuilder p = new StringBuilder("/" + bucket);
        for (String part : folderPath.split("/")) {
            p.append('/').append(part);
            try {
                sftp.mkdir(p.toString());
            } catch (SftpException e) {
                if (e.getStatus() != org.apache.sshd.sftp.common.SftpConstants.SSH_FX_FILE_ALREADY_EXISTS
                        && e.getStatus() != org.apache.sshd.sftp.common.SftpConstants.SSH_FX_FAILURE) {
                    throw e;
                }
            }
        }
    }

    @Override
    public void upload(String bucket, String key, Path local) throws IOException {
        mkdirs(bucket, key);
        try (InputStream in = Files.newInputStream(local); OutputStream out = sftp.write(path(bucket, key))) {
            in.transferTo(out);
        }
    }

    @Override
    public void download(String bucket, String key, Path local) throws IOException {
        try (InputStream in = sftp.read(path(bucket, key)); OutputStream out = Files.newOutputStream(local)) {
            in.transferTo(out);
        }
    }

    @Override
    public void delete(String bucket, String key) throws IOException {
        sftp.remove(path(bucket, key));
    }

    @Override
    public List<String> list(String bucket, String prefix) throws IOException {
        List<String> names = new ArrayList<>();
        for (DirEntry e : sftp.readDir(path(bucket, prefix))) {
            String n = e.getFilename();
            if (n.equals(".") || n.equals("..")) {
                continue;
            }
            names.add(e.getAttributes().isDirectory() ? n + "/" : n);
        }
        return names;
    }

    private void mkdirs(String bucket, String key) throws IOException {
        int idx = key.lastIndexOf('/');
        if (idx > 0) {
            createFolder(bucket, key.substring(0, idx));
        }
    }

    private static String path(String bucket, String key) {
        return "/" + bucket + "/" + key;
    }

    @Override
    public void close() throws IOException {
        if (sftp != null) {
            sftp.close();
        }
        if (session != null) {
            session.close();
        }
        if (ssh != null) {
            ssh.stop();
        }
    }
}
