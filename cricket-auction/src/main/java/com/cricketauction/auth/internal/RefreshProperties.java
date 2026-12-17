package com.cricketauction.auth.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Refresh-token (device session) settings, ADR-0016. */
@ConfigurationProperties("app.security.refresh")
public record RefreshProperties(@DefaultValue("90d") Duration inactivityLifetime,
                                @DefaultValue("60s") Duration reuseGrace) {
}
