package io.shipcheck.backend.embedded;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.jboss.logging.Logger;

/**
 * The two moments of the application that the embedded database cares about (outside the {@code desktop} profile
 * there is no {@link DesktopLauncher} and both do nothing): the start, which the log says in JSON like every other
 * event, and the end of the shutdown observers, after which the database may stop.
 */
@ApplicationScoped
public class DesktopLifecycle {

    private static final Logger LOG = Logger.getLogger(DesktopLifecycle.class);

    void onStart(@Observes StartupEvent event) {
        DesktopLauncher.active().ifPresent(launcher -> launcher.report(message -> LOG.info(message)));
    }

    /** Last of the observers of the stop event: a run in progress has ended (RunWorker) while the database still serves it. */
    void onStop(@Observes @Priority(Integer.MAX_VALUE) ShutdownEvent event) {
        DesktopLauncher.active().ifPresent(DesktopLauncher::applicationStopped);
    }
}
