package com.cricketauction.media.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Refuses to start with in-memory blob storage outside {@code local} and {@code test} profiles,
 * or with invalid {@code app.blob.*} settings.
 */
@Component
class MediaStartupCheck implements InitializingBean {

    private static final Set<String> LOCAL_AND_TEST = Set.of("local", "test");

    private final Environment environment;
    private final BlobProperties properties;

    MediaStartupCheck(Environment environment, BlobProperties properties) {
        this.environment = environment;
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        String[] active = environment.getActiveProfiles();
        Set<String> profiles = Set.of(active.length > 0 ? active : environment.getDefaultProfiles());
        check(profiles, properties);
    }

    static void check(Set<String> profiles, BlobProperties properties) {
        List<String> problems = new ArrayList<>();
        boolean localOrTest = LOCAL_AND_TEST.containsAll(profiles);

        if (!BlobProperties.MEMORY.equals(properties.provider())
                && !BlobProperties.S3.equals(properties.provider())) {
            problems.add("app.blob.provider must be 'memory' or 's3'");
        }
        if (BlobProperties.MEMORY.equals(properties.provider()) && !localOrTest) {
            problems.add("app.blob.provider=memory is allowed only in the local and test profiles");
        }
        if (BlobProperties.S3.equals(properties.provider()) && properties.bucket().isBlank()) {
            problems.add("app.blob.bucket (BLOB_BUCKET) must be set when app.blob.provider=s3");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Invalid media configuration: " + String.join("; ", problems));
        }
    }
}
