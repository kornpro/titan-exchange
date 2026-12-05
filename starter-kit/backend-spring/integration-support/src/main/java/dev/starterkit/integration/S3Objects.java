package dev.starterkit.integration;

import java.nio.file.Path;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

/** Stream files to and from a single configured bucket. Close every returned download stream. */
public class S3Objects {
    private final S3Client client;
    private final String bucket;

    public S3Objects(S3Client client, String bucket) {
        if (bucket.isBlank()) {
            throw new IllegalArgumentException("S3 bucket must be configured");
        }
        this.client = client;
        this.bucket = bucket;
    }

    public void upload(String key, Path file, String contentType) {
        client.putObject(request -> request.bucket(bucket).key(key).contentType(contentType), RequestBody.fromFile(file));
    }

    public ResponseInputStream<GetObjectResponse> download(String key) {
        return client.getObject(request -> request.bucket(bucket).key(key));
    }
}
