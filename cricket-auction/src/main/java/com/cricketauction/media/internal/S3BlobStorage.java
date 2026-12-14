package com.cricketauction.media.internal;

import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.media.StoredBlob;
import java.net.URI;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * MinIO / S3-compatible {@link BlobStorage} adapter (ADR-0008, FEAT-004).
 */
@Component
@ConditionalOnProperty(name = "app.blob.provider", havingValue = "s3", matchIfMissing = true)
class S3BlobStorage implements BlobStorage, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(S3BlobStorage.class);

    private final S3Client s3;
    private final String bucket;
    private final Object bucketLock = new Object();
    private volatile boolean bucketReady;

    S3BlobStorage(BlobProperties properties) {
        this.bucket = properties.bucket();
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(properties.region()))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(true)
                        .chunkedEncodingEnabled(false)
                        .build());
        if (!properties.endpoint().isBlank()) {
            builder.endpointOverride(URI.create(properties.endpoint()));
        }
        if (!properties.accessKey().isBlank() || !properties.secretKey().isBlank()) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.builder().build());
        }
        this.s3 = builder.build();
    }

    @Override
    public void put(String key, String contentType, byte[] bytes) {
        FinalLog.timed("blob", "blob.put", () -> {
            try {
                ensureBucket();
                s3.putObject(
                        PutObjectRequest.builder()
                                .bucket(bucket)
                                .key(key)
                                .contentType(contentType)
                                .contentLength((long) bytes.length)
                                .build(),
                        RequestBody.fromBytes(bytes));
                return null;
            } catch (SdkException e) {
                throw unavailable("put", key, e);
            }
        });
    }

    @Override
    public Optional<StoredBlob> get(String key) {
        return FinalLog.timed("blob", "blob.get", () -> {
            try {
                ResponseBytes<GetObjectResponse> response = s3.getObjectAsBytes(
                        GetObjectRequest.builder().bucket(bucket).key(key).build());
                return Optional.of(new StoredBlob(response.response().contentType(), response.asByteArray()));
            } catch (NoSuchKeyException | NoSuchBucketException e) {
                return Optional.empty();
            } catch (S3Exception e) {
                if (e.statusCode() == 404) {
                    return Optional.empty();
                }
                throw unavailable("get", key, e);
            } catch (SdkException e) {
                throw unavailable("get", key, e);
            }
        });
    }

    @Override
    public void delete(String key) {
        FinalLog.timed("blob", "blob.delete", () -> {
            try {
                s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
                return null;
            } catch (NoSuchKeyException | NoSuchBucketException e) {
                return null;
            } catch (S3Exception e) {
                if (e.statusCode() == 404) {
                    return null;
                }
                throw unavailable("delete", key, e);
            } catch (SdkException e) {
                throw unavailable("delete", key, e);
            }
        });
    }

    private void ensureBucket() {
        if (bucketReady) {
            return;
        }
        synchronized (bucketLock) {
            if (bucketReady) {
                return;
            }
            try {
                s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            } catch (NoSuchBucketException e) {
                createBucketIfAbsent();
            } catch (S3Exception e) {
                if (e.statusCode() == 404) {
                    createBucketIfAbsent();
                } else {
                    throw e;
                }
            }
            bucketReady = true;
        }
    }

    private void createBucketIfAbsent() {
        try {
            s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
        } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException ignored) {
            // Concurrent creation succeeded elsewhere.
        }
    }

    private static ApiException unavailable(String op, String key, SdkException e) {
        log.error("Blob storage {} failed for key {}", op, key, e);
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "BLOB_STORAGE_UNAVAILABLE",
                "Blob storage is temporarily unavailable.");
    }

    @Override
    public void destroy() {
        s3.close();
    }
}
