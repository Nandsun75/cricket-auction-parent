package com.cricketauction;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

/**
 * Fails the build when a module uses another module's internals (anything outside its top-level
 * package) or when modules depend on each other in a cycle.
 */
class ModularityTest {

    private final ApplicationModules modules = ApplicationModules.of(CricketAuctionApplication.class);

    @Test
    void moduleBoundariesAreRespected() {
        modules.verify();
    }
}
