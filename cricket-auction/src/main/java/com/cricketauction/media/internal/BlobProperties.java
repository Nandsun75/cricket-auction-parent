package com.cricketauction.media.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Blob storage provider selection and S3/MinIO connection settings (ADR-0008). */
@ConfigurationProperties("app.blob")
public record BlobProperties(
        @DefaultValue("s3") String provider,
        @DefaultValue("http://localhost:9000") String endpoint,
        @DefaultValue("cricket-auction") String bucket,
        @DefaultValue("us-east-1") String region,
        @DefaultValue("") String accessKey,
        @DefaultValue("") String secretKey) {

    public static final String MEMORY = "memory";
    public static final String S3 = "s3";

    public BlobProperties {
        provider = provider == null || provider.isBlank() ? S3 : provider.strip();
        endpoint = endpoint == null ? "" : endpoint.strip();
        bucket = bucket == null ? "" : bucket.strip();
        region = region == null || region.isBlank() ? "us-east-1" : region.strip();
        accessKey = accessKey == null ? "" : accessKey;
        secretKey = secretKey == null ? "" : secretKey;
    }
}
