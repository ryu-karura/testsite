package com.example.storagetest.client;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CommonPrefix;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.S3Object;

/** S3 API over HTTPS（AWS SDK for Java v2、path-style）。 */
public class S3HttpsClient implements StorageClient {
    private final String endpoint;
    private final String region;
    private final String accessKey;
    private final String secretKey;
    private S3Client s3;

    public S3HttpsClient(String endpoint, String region, String accessKey, String secretKey) {
        this.endpoint = endpoint;
        this.region = region;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
    }

    @Override
    public String protocol() {
        return "https";
    }

    @Override
    public void connect() {
        s3 = S3Client.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
                .forcePathStyle(true)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
        s3.listBuckets();
    }

    @Override
    public void createBucket(String bucket) {
        s3.createBucket(b -> b.bucket(bucket));
    }

    @Override
    public void createFolder(String bucket, String folderPath) {
        // S3 にフォルダの実体はないため、末尾 "/" の 0 byte オブジェクト（ディレクトリマーカー）を置く
        s3.putObject(b -> b.bucket(bucket).key(folderPath + "/"), RequestBody.empty());
    }

    @Override
    public void upload(String bucket, String key, Path local) {
        s3.putObject(b -> b.bucket(bucket).key(key), RequestBody.fromFile(local));
    }

    @Override
    public void download(String bucket, String key, Path local) throws Exception {
        Files.deleteIfExists(local);
        s3.getObject(b -> b.bucket(bucket).key(key), local);
    }

    @Override
    public void delete(String bucket, String key) {
        s3.deleteObject(b -> b.bucket(bucket).key(key));
    }

    @Override
    public List<String> list(String bucket, String prefix) {
        List<String> names = new ArrayList<>();
        ListObjectsV2Response res = s3.listObjectsV2(b -> b.bucket(bucket).prefix(prefix).delimiter("/"));
        for (CommonPrefix p : res.commonPrefixes()) {
            names.add(p.prefix().substring(prefix.length()));
        }
        for (S3Object o : res.contents()) {
            String n = o.key().substring(prefix.length());
            if (!n.isEmpty()) {
                names.add(n);
            }
        }
        return names;
    }

    /** 検証用: 接頭辞配下の生キー一覧（ディレクトリマーカー含む）。 */
    public List<String> rawKeys(String bucket) {
        List<String> keys = new ArrayList<>();
        s3.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(bucket).build())
                .contents().forEach(o -> keys.add(o.key()));
        return keys;
    }

    /** 後片付け: 全オブジェクト削除後にバケット削除。 */
    public void deleteBucketRecursive(String bucket) {
        for (String k : rawKeys(bucket)) {
            s3.deleteObject(b -> b.bucket(bucket).key(k));
        }
        s3.deleteBucket(b -> b.bucket(bucket));
    }

    public boolean bucketExists(String bucket) {
        return s3.listBuckets().buckets().stream().anyMatch(b -> b.name().equals(bucket));
    }

    @Override
    public void close() {
        if (s3 != null) {
            s3.close();
        }
    }
}
