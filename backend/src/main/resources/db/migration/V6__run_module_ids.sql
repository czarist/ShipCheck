-- B10: the modules a run is for (docs/api.md 0.4.0, `moduleIds` of POST /projects/{projectId}/runs).
--
-- NULL means every module that applies, exactly as before 0.4.0 (every row that exists, and every run whose request
-- has no `moduleIds`). Otherwise the ids of the modules that the request named, 1 to 32 of them, each a module id
-- (lower snake case, at most 40 characters); the core never names itself, and the API refuses an id that is not
-- compiled in, so the table only guards the shape. The worker reads the column when it takes the run up, so a run that
-- was queued before a restart is processed with the list it was asked with. The run does not echo it: the rows of
-- run_module show which modules ran and which were skipped.
ALTER TABLE analysis_run ADD COLUMN module_ids text[];

ALTER TABLE analysis_run ADD CONSTRAINT run_module_ids_shape CHECK (
    module_ids IS NULL OR (
        array_ndims(module_ids) = 1
        AND cardinality(module_ids) BETWEEN 1 AND 32
        AND array_position(module_ids, NULL) IS NULL
        AND array_to_string(module_ids, ',') ~ '^[a-z][a-z0-9_]{0,39}(,[a-z][a-z0-9_]{0,39}){0,31}$'
    )
);
