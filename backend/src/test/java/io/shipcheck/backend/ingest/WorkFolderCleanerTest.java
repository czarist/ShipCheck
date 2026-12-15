package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The cleanup of start-up (docs/api.md, "Zip"): in the background, never delaying readiness. */
@Tag("unit")
class WorkFolderCleanerTest {

    @TempDir
    Path tmp;

    @Test
    void givenLeftoversOfACrash_whenTheApplicationStarts_thenTheyAreDeletedInTheBackground() throws Exception {
        WorkFolders folders = new WorkFolders(tmp.resolve("work"));
        Path left = Files.createDirectories(tmp.resolve("work/runs").resolve(UUID.randomUUID().toString()));
        Files.writeString(left.resolve("f.txt"), "x");

        new WorkFolderCleaner(folders).onStart(null);

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (Files.exists(left) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertFalse(Files.exists(left), "the leftover is deleted");
    }

    @Test
    void givenACleanupThatTakesAWhile_whenTheApplicationStarts_thenTheObserverReturnsAtOnceOnADaemonThread() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        WorkFolders slow = new WorkFolders(tmp.resolve("work")) {
            @Override
            int deleteLeftovers() {
                worker.set(Thread.currentThread());
                started.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 0;
            }
        };

        long begin = System.nanoTime();
        new WorkFolderCleaner(slow).onStart(null);
        long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);

        assertTrue(started.await(10, TimeUnit.SECONDS));
        assertTrue(took < 2000, "readiness is not delayed: " + took + " ms");
        assertTrue(worker.get().isDaemon());
        assertEquals("shipcheck-work-cleaner", worker.get().getName());
        assertTrue(worker.get().isAlive(), "still busy while the observer has returned");
        release.countDown();
    }

    @Test
    void givenAFailureWhileListing_whenCleaned_thenTheCountIsWhatWasDeleted() throws IOException {
        Path runs = Files.createDirectories(tmp.resolve("work/runs"));
        Files.writeString(runs.resolve("a-file"), "x");

        assertEquals(1, new WorkFolders(tmp.resolve("work")).deleteLeftovers());
    }
}
