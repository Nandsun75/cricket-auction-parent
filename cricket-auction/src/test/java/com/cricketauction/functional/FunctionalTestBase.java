package com.cricketauction.functional;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Normal base for functional tests (owned by the functional-tester agent): the shared PostgreSQL container, the
 * per-IP limit, the daily SMS cap and the guest-session per-IP daily limit (FEAT-029, ADR-0026) raised so the whole
 * suite can register many users and open many guest sessions from 127.0.0.1.
 * Everything else keeps its default; tests that need other values use their own context.
 * Tests that must set {@code per-ip.hourly}, {@code daily-sms-cap} or the datasource themselves extend
 * {@link FunctionalTestSupport} instead.
 */
public abstract class FunctionalTestBase extends FunctionalTestSupport {

    @DynamicPropertySource
    static void sharedDatabaseAndRaisedLimits(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.security.otp.per-ip.hourly", () -> "100000");
        registry.add("app.security.otp.daily-sms-cap", () -> "100000");
        registry.add("app.auth.guest.max-per-ip-per-day", () -> "100000");
    }
}
