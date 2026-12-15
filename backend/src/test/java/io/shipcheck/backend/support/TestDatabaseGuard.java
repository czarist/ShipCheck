package io.shipcheck.backend.support;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.interceptor.Interceptor;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Fail closed: an application of a {@code @QuarkusTest} that is configured on a database that is not a test database
 * does not start (see {@link TestDatabases}). It runs before every other start-up observer, so the modules are not
 * recorded and no test runs on it. Flyway has run by then, as it does at every start of the application; what the
 * guard stops is the tests, which delete and insert. It cannot run earlier: Flyway's migration at start is a start
 * action of the application that comes before every {@code StartupEvent} observer, and the URL that counts is the
 * one the test resource and the profile hand to the application at that moment, which no check of the build (the
 * only thing that runs earlier) can see. {@link TestDatabaseResource} always hands a test database, so the guard
 * matters for the profiles that opt out of it and for an environment that sets the URL itself.
 */
@ApplicationScoped
public class TestDatabaseGuard {

    @ConfigProperty(name = "quarkus.datasource.jdbc.url")
    String url;

    private volatile String checked;

    void onStart(@Observes @Priority(Interceptor.Priority.PLATFORM_BEFORE) StartupEvent event) {
        TestDatabases.requireTestUrl(url);
        checked = TestDatabases.nameOf(url);
    }

    /** The name of the database that the guard accepted at the start, or null if it has not run. */
    public String checkedDatabase() {
        return checked;
    }
}
