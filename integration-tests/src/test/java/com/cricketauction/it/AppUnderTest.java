package com.cricketauction.it;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Starts the packaged application jar (black box) next to real infrastructure, once per test run.
 * Tests talk to it only over HTTP ({@link #baseUrl()}) and, when a story needs it, directly to its database.
 */
public final class AppUnderTest {

    public static final Network NETWORK = Network.newNetwork();

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine")
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres")
            .withDatabaseName("cricket_auction");

    public static final GenericContainer<?> APP = new GenericContainer<>("eclipse-temurin:25-jre")
            .withNetwork(NETWORK)
            .withCopyFileToContainer(MountableFile.forHostPath(appJar()), "/app/app.jar")
            .withCommand("java", "-jar", "/app/app.jar")
            .withEnv("SPRING_PROFILES_ACTIVE", "dev")
            .withEnv("DB_URL", "jdbc:postgresql://postgres:5432/cricket_auction")
            .withEnv("APP_JWT_SECRET", randomSecret())
            .withExposedPorts(8080)
            .dependsOn(POSTGRES)
            .waitingFor(Wait.forHttp("/actuator/health").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(2)));

    static {
        POSTGRES.start();
        APP.withEnv("DB_USERNAME", POSTGRES.getUsername())
           .withEnv("DB_PASSWORD", POSTGRES.getPassword())
           .start();
    }

    private AppUnderTest() {
    }

    public static String baseUrl() {
        return "http://" + APP.getHost() + ":" + APP.getMappedPort(8080);
    }

    public static String appLogs() {
        return APP.getLogs();
    }

    private static Path appJar() {
        Path jar = Path.of(System.getProperty("app.jar", "../cricket-auction/target/cricket-auction.jar"));
        if (!Files.exists(jar)) {
            throw new IllegalStateException("Application jar not found at " + jar.toAbsolutePath()
                    + ". Build it first: ./mvnw -pl cricket-auction -am package -DskipTests");
        }
        return jar;
    }

    private static String randomSecret() {
        byte[] key = new byte[48];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }
}
