package com.pms.service;

import com.pms.config.PrivateFileProperties;
import com.pms.exception.PrivateFileNotFoundException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * S3 {@link PrivateFileStorage} (FEATURE_2612_19 / D26).
 *
 * <p>For the private bucket only: it makes no public address and is never mixed with the photo storage
 * {@link ImageStorageService}. The {@link S3Client} bean exists on dev and prod only, so on local and test this is never
 * ready.
 *
 * <p>⚠️ No ACL is set on a put — the bucket blocks public access and has ACLs disabled.
 */
@Service
public class S3PrivateFileStorage implements PrivateFileStorage {

    private final ObjectProvider<S3Client> s3Client;
    private final PrivateFileProperties properties;

    public S3PrivateFileStorage(ObjectProvider<S3Client> s3Client, PrivateFileProperties properties) {
        this.s3Client = s3Client;
        this.properties = properties;
    }

    @Override
    public boolean isReady() {
        String bucket = properties.getBucket();
        return bucket != null && !bucket.isBlank() && s3Client.getIfAvailable() != null;
    }

    @Override
    public void put(String key, byte[] content, String contentType) {
        client().putObject(PutObjectRequest.builder()
                        .bucket(properties.getBucket())
                        .key(key)
                        .contentType(contentType)
                        .build(),
                RequestBody.fromBytes(content));
    }

    @Override
    public byte[] get(String key) {
        S3Client client = client();
        try {
            return client.getObjectAsBytes(GetObjectRequest.builder()
                    .bucket(properties.getBucket())
                    .key(key)
                    .build()).asByteArray();
        } catch (NoSuchKeyException e) {
            throw new PrivateFileNotFoundException(key, e);
        }
    }

    private S3Client client() {
        if (!isReady()) {
            throw new IllegalStateException("Private file storage is not configured");
        }
        return s3Client.getIfAvailable();
    }
}
