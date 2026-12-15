package io.shipcheck.backend.module;

/**
 * An analyzer compiled into the backend: one CDI bean with a unique id that is also the prefix of its
 * finding codes. A module knows one kind of problem and nothing about HTTP, the database or the user
 * interface (docs/module-interface.md).
 */
public interface AnalyzerModule {

    /** Identity, versions and everything the module can emit. Called at start-up. */
    ModuleDescriptor descriptor();

    /** Start-up self check: load rule tables and data files. Default: ready. */
    default ModuleHealth selfCheck() {
        return ModuleHealth.READY;
    }

    /** Cheap and pure: is there anything here for this module? Reads the inventory, not file contents. */
    boolean appliesTo(AnalysisContext context);

    /** The analysis. Deterministic. Reports through {@code context.findings()}. */
    void analyze(AnalysisContext context) throws InterruptedException;
}
