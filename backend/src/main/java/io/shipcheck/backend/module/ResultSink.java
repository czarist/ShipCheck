package io.shipcheck.backend.module;

import java.util.Map;

/**
 * The optional second output of a module: one JSON document per module and run (docs/module-interface.md,
 * "Output channels"). The core stores it when the module's row ends {@code completed}, and
 * {@code GET /runs/{runId}/modules/{moduleId}/result} serves it.
 */
public interface ResultSink {

    /**
     * Puts the document of the run; a second call with the same schema replaces the first.
     *
     * @param schema {@code <moduleId>.<name>/<version>}, for example {@code build_integrity.summary/1}
     * @param document a tree of {@code Map<String, Object>}, {@code List}, {@code String}, {@code Long} or
     *     {@code Integer}, {@code Boolean} and {@code null}
     * @throws InvalidResultException when the document breaks the rules of the module interface (a defect of the module)
     */
    void put(String schema, Map<String, Object> document);
}
