package io.shipcheck.backend.support;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.util.Map;

/**
 * A database of its own for the application of every {@code @QuarkusTest}: empty when the application starts (so
 * Flyway and the start-up recording run for real), named {@code shipcheck_it_<random>}, dropped when the application
 * stops (or when the JVM ends: {@link ThrowawayDatabase} drops every database that is still open in a shutdown hook).
 * The tests empty and fill tables, so they never share a database with the development backend of the same
 * Compose PostgreSQL. Before it creates its own it drops the databases that a killed run left behind
 * ({@link ThrowawayDatabase#dropStale()}: older than two hours, and PostgreSQL itself refuses while a session is
 * connected). A test profile that needs no database
 * (or a different one) opts out with {@code disableGlobalTestResources()}.
 */
public class TestDatabaseResource implements QuarkusTestResourceLifecycleManager {

    /** Registers the resource for every Quarkus test of the module. */
    @QuarkusTestResource(TestDatabaseResource.class)
    public static class Registration {}

    private ThrowawayDatabase database;

    @Override
    public Map<String, String> start() {
        ThrowawayDatabase.dropStale();
        database = ThrowawayDatabase.createEmpty();
        // The user and the password are the ones of the Compose service (the same server); only the database differs.
        return Map.of("quarkus.datasource.jdbc.url", database.jdbcUrl());
    }

    @Override
    public void stop() {
        if (database != null) {
            database.close();
            database = null;
        }
    }
}
