package com.faforever.server.integration;

import io.quarkus.test.common.DevServicesContext;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jspecify.annotations.Nullable;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.ContainerLaunchException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.output.ToStringConsumer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.utility.DockerImageName;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

/// Migrates the Dev Services MariaDB with the `faforever/faf-db-migrations` image for `faf.minimum-database-version`,
/// so the tests run against the oldest schema the service accepts.
///
/// Quarkus shares a test resource only between classes that declare it identically, so every integration test class
/// declares `@WithTestResource(FafDbMigrationResource.class)` without arguments.
///
/// The container reaches the database through the host port Dev Services mapped (`host.testcontainers.internal`). It
/// connects as `root` by default (init arg `user`), because the baseline migration creates triggers with
/// `DEFINER=root`.
public class FafDbMigrationResource implements QuarkusTestResourceLifecycleManager,
        DevServicesContext.ContextAware {

    static final String IMAGE_REPOSITORY = "faforever/faf-db-migrations";
    static final String MINIMUM_VERSION_PROPERTY = "faf.minimum-database-version";

    private static final String DATASOURCE_PREFIX = "quarkus.datasource.";
    private static final String CONTAINER_HOST = "host.testcontainers.internal";
    private static final Duration MIGRATION_TIMEOUT = Duration.ofMinutes(5);

    private String user = "root";
    private @Nullable DevServicesContext devServicesContext;

    @Override
    public void init(Map<String, String> initArgs) {
        user = initArgs.getOrDefault("user", user);
    }

    @Override
    public void setIntegrationTestContext(DevServicesContext context) {
        devServicesContext = context;
    }

    @Override
    public Map<String, String> start() {
        if (devServicesContext == null) {
            throw new IllegalStateException("No Dev Services context, the migrations need the Dev Services database");
        }
        Map<String, String> properties = devServicesContext.devServicesProperties();
        URI database = URI.create(
                requireProperty(properties, DATASOURCE_PREFIX + "jdbc.url").substring("jdbc:".length()));
        String password = requireProperty(properties, DATASOURCE_PREFIX + "password");

        migrate(database, password);

        return Map.of();
    }

    private void migrate(URI database, String password) {
        int minimumVersion = ConfigProvider.getConfig().getValue(MINIMUM_VERSION_PROPERTY, Integer.class);
        String image = "%s:v%d".formatted(IMAGE_REPOSITORY, minimumVersion);

        Testcontainers.exposeHostPorts(database.getPort());
        String flywayUrl = "jdbc:mariadb://%s:%d%s?ssl=false".formatted(CONTAINER_HOST, database.getPort(),
                                                                        database.getPath());

        ToStringConsumer output = new ToStringConsumer();
        try (GenericContainer<?> migrations = new GenericContainer<>(DockerImageName.parse(image))
                .withCommand("migrate")
                .withEnv("FLYWAY_URL", flywayUrl)
                .withEnv("FLYWAY_USER", user)
                .withEnv("FLYWAY_PASSWORD", password)
                .withEnv("FLYWAY_CONNECT_RETRIES", "10")
                .withLogConsumer(output)
                .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(MIGRATION_TIMEOUT))) {
            migrations.start();
        } catch (ContainerLaunchException e) {
            // Logging doesn't work this early in the test lifecycle, so the Flyway output goes in the exception
            throw new IllegalStateException(
                    "Running %s against %s failed:%n%s".formatted(image, flywayUrl, output.toUtf8String()), e);
        }
    }

    @Override
    public void stop() {
        // The migration container is gone once start() returns, and Dev Services owns the database
    }

    private static String requireProperty(Map<String, String> properties, String key) {
        String value = properties.get(key);
        if (value == null) {
            throw new IllegalStateException(
                    "Dev Services did not provide %s (provided: %s), is the MariaDB Dev Service enabled for the test profile?"
                            .formatted(key, properties.keySet()));
        }
        return value;
    }
}
