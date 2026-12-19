package com.cricketauction.functional;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base for the FEAT-030 functional tests (guest keeps their auctions on register or login). Same setup as
 * {@link FunctionalTestBase} plus the resend wait shortened to 200 ms and the hourly per-number limit raised, so a
 * number can register and then log in again within one test. All FEAT-030 classes share this one context.
 */
abstract class GuestUpgradeTestBase extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortResendAndHighHourly(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
        registry.add("app.security.otp.per-number.hourly", () -> "1000");
    }
}
