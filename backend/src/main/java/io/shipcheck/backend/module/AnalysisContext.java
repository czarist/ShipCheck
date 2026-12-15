package io.shipcheck.backend.module;

import java.time.Clock;

/** Everything {@link AnalyzerModule#analyze} receives. It has no database, no network and no AI handle. */
public interface AnalysisContext {

    RunInfo run();

    InputFiles files();

    EngineProfile engine();

    FindingSink findings();

    /** For metadata only, never for a result (D2). */
    Clock clock();

    Cancellation cancellation();
}
