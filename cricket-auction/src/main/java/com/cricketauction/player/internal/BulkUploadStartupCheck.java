package com.cricketauction.player.internal;

import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Refuses to start when the test-only bulk upload pacing is set outside the local and test profiles (FEAT-005). */
@Component
class BulkUploadStartupCheck implements InitializingBean {

    private static final Set<String> LOCAL_AND_TEST = Set.of("local", "test");

    private final Environment environment;
    private final BulkUploadProperties properties;

    BulkUploadStartupCheck(Environment environment, BulkUploadProperties properties) {
        this.environment = environment;
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        String[] active = environment.getActiveProfiles();
        check(Set.of(active.length > 0 ? active : environment.getDefaultProfiles()), properties);
    }

    static void check(Set<String> profiles, BulkUploadProperties properties) {
        if (!properties.batchDelayMs().isZero() && !LOCAL_AND_TEST.containsAll(profiles)) {
            throw new IllegalStateException(
                    "Invalid bulk upload configuration: app.player.bulk.batch-delay-ms is allowed only in the "
                            + "local and test profiles");
        }
    }
}
