package io.shipcheck.backend.settings;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/** In-memory stand-ins for the database row and the key store, with a shared log of what was done in which order. */
final class SettingsFakes {

    private SettingsFakes() {}

    /**
     * The settings row, in memory. A save can be made to fail the way a database failure does: {@code failOnSave} fails
     * every save, {@code failSaveAt} the n-th (counted from 1 in {@code saveCalls}).
     */
    static final class MemoryRepository extends SettingsRepository {

        final List<String> log;
        volatile Settings stored = Settings.defaults();
        volatile boolean failOnSave;
        volatile boolean failOnLoad;
        volatile int failSaveAt;
        volatile int saveCalls;

        MemoryRepository(List<String> log) {
            super(null);
            this.log = log;
        }

        @Override
        public Settings load() {
            if (failOnLoad) {
                throw new IllegalStateException("the database is down");
            }
            return stored;
        }

        @Override
        public void save(Settings settings, Instant now) {
            log.add("save");
            saveCalls++;
            if (failOnSave || saveCalls == failSaveAt) {
                throw new IllegalStateException("the database is down");
            }
            stored = settings;
        }
    }

    /** The key store, in memory. */
    static final class MemoryStore implements SecretStore {

        final List<String> log;
        volatile String key;
        boolean failOnPut;
        boolean failOnRead;
        boolean failOnClear;
        /** The reads that a test forbids (a disabled AI must not read the key). */
        boolean readsForbidden;
        /** Runs inside {@code put}, before the key is stored (a test holds a write here). */
        volatile Runnable duringPut;

        MemoryStore(List<String> log) {
            this.log = log;
        }

        @Override
        public void put(String value) {
            log.add("put");
            Runnable hook = duringPut;
            if (hook != null) {
                hook.run();
            }
            if (failOnPut) {
                throw new SecretStoreException("the key store is locked");
            }
            key = value;
        }

        @Override
        public Optional<String> read() {
            log.add("read");
            if (readsForbidden) {
                throw new AssertionError("the key store was read");
            }
            if (failOnRead) {
                throw new SecretStoreException("the key store is locked");
            }
            return Optional.ofNullable(key);
        }

        @Override
        public void clear() {
            log.add("clear");
            if (failOnClear) {
                throw new SecretStoreException("the key store is locked");
            }
            key = null;
        }
    }

    static List<String> newLog() {
        return new CopyOnWriteArrayList<>();
    }
}
