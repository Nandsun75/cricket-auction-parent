package com.cricketauction.media.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MediaStartupCheckTest {

    private static BlobProperties memory() {
        return new BlobProperties("memory", "", "", "us-east-1", "", "");
    }

    private static BlobProperties s3(String bucket) {
        return new BlobProperties("s3", "http://localhost:9000", bucket, "us-east-1", "k", "s");
    }

    @Test
    void memoryProviderIsAllowedInLocalAndTestOnly() {
        assertThatCode(() -> MediaStartupCheck.check(Set.of("local"), memory())).doesNotThrowAnyException();
        assertThatCode(() -> MediaStartupCheck.check(Set.of("test"), memory())).doesNotThrowAnyException();

        for (String profile : List.of("dev", "uat", "prod")) {
            assertThatThrownBy(() -> MediaStartupCheck.check(Set.of(profile), memory()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("memory");
        }
    }

    @Test
    void s3ProviderRequiresBucketAndRejectsUnknownProvider() {
        assertThatCode(() -> MediaStartupCheck.check(Set.of("prod"), s3("cricket-auction")))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> MediaStartupCheck.check(Set.of("prod"), s3(" ")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("BLOB_BUCKET");

        assertThatThrownBy(() -> MediaStartupCheck.check(Set.of("local"),
                new BlobProperties("gcs", "", "b", "us-east-1", "", "")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.blob.provider");
    }
}
