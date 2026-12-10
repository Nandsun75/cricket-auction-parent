package com.cricketauction;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * CricketAuction modular monolith. Each direct sub-package is an application module
 * (verified by Spring Modulith in {@code ModularityTest}).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class CricketAuctionApplication {

    public static void main(String[] args) {
        SpringApplication.run(CricketAuctionApplication.class, args);
    }
}
