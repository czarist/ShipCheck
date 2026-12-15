package io.shipcheck.backend.support;

/**
 * Creates a throwaway database and ends the JVM without closing it, so that {@link ThrowawayDatabaseTest} can see
 * that the shutdown hook drops it. It prints {@code DB=<name>} as its last line.
 */
public final class ThrowawayDatabaseHookProbe {

    private ThrowawayDatabaseHookProbe() {}

    public static void main(String[] args) {
        ThrowawayDatabase database = ThrowawayDatabase.createEmpty();
        System.out.println("DB=" + database.name());
    }
}
