package io.shipcheck.backend.module;

import java.time.Clock;

/** Everything {@link AnalyzerModule#analyze} receives. It has no database, no network and no AI handle. */
public interface AnalysisContext {

    RunInfo run();

    InputFiles files();

    EngineProfile engine();

    FindingSink findings();

    /** The optional second output: one result document per module and run. */
    ResultSink results();

    /** For metadata, never for a result, except a time bound that the module's format document states (D2, 0.1.5). */
    Clock clock();

    Cancellation cancellation();
}
