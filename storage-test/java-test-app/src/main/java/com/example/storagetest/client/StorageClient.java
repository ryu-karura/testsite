package com.example.storagetest.client;

import java.nio.file.Path;
import java.util.List;

/** プロトコル共通の操作インタフェース。パスは「bucket + key（/区切り）」で表す。 */
public interface StorageClient extends AutoCloseable {
    String protocol();

    void connect() throws Exception;

    void createBucket(String bucket) throws Exception;

    /** フォルダ作成。folderPath は "a/b" 形式（先頭・末尾の / は不要）。 */
    void createFolder(String bucket, String folderPath) throws Exception;

    void upload(String bucket, String key, Path local) throws Exception;

    void download(String bucket, String key, Path local) throws Exception;

    void delete(String bucket, String key) throws Exception;

    /** prefix 直下の名前一覧（フォルダは末尾 "/" 付き）。prefix は "" または "a/b/"。 */
    List<String> list(String bucket, String prefix) throws Exception;

    @Override
    void close() throws Exception;
}
