package io.shipcheck.backend.ingest;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;

/**
 * Deletes the work folders that a crash left behind (docs/api.md, "Zip"). It runs on a thread of its own after the
 * application has started, so it never delays readiness, and removes only folders of {@code <work>/runs} that no run
 * is using, without following a link.
 */
@ApplicationScoped
public class WorkFolderCleaner {

    private final WorkFolders folders;

    @Inject
    public WorkFolderCleaner(WorkFolders folders) {
        this.folders = folders;
    }

    void onStart(@Observes StartupEvent event) {
        Thread cleaner = new Thread(folders::deleteLeftovers, "shipcheck-work-cleaner");
        cleaner.setDaemon(true);
        cleaner.start();
    }
}
