-- B7: the result document of a module in a run (docs/module-interface.md "Output channels", docs/api.md
-- "GET /runs/{runId}/modules/{moduleId}/result").
--
-- One row per run and module that put a document and ended `completed` (the core stores it in the same transaction
-- as the module's final status and findings, so a client never sees a completed module whose document is missing).
-- The row belongs to the module's row in the run (`run_module`, which has the module's own version and status), so a
-- document of a module that did not take part in the run cannot exist. Deleting the run deletes the document.
--
-- `schema` is the name the module gave it ("build_integrity.summary/1"), in the namespace of the module. `document`
-- is a JSON object. Its size (64 KiB of canonical JSON) and its shape (no floating point, bounded depth) are checked
-- by the sink of the module interface before it gets here; the constraints below are the last line, not the first.
--
-- The column is `jsonb`: the database keeps the document as a tree and does not keep the order of its members, so the
-- order that the sink wrote (sorted by name) is not what a query on the column returns. The endpoint answers the
-- document as a JSON object, and a JSON object has no order that a client may rely on (docs/api.md).
CREATE TABLE module_result (
    run_id    uuid  NOT NULL,
    module_id text  NOT NULL REFERENCES module (id),
    schema    text  NOT NULL,
    document  jsonb NOT NULL,
    PRIMARY KEY (run_id, module_id),
    CONSTRAINT module_result_run_module FOREIGN KEY (run_id, module_id)
        REFERENCES run_module (run_id, module_id) ON DELETE CASCADE,
    CONSTRAINT module_result_schema_format CHECK (
        char_length(schema) <= 100 AND schema ~ '^[a-z][a-z0-9_]*\.[a-z][a-z0-9_]*/[1-9][0-9]*$'),
    CONSTRAINT module_result_schema_in_namespace CHECK (starts_with(schema, module_id || '.')),
    CONSTRAINT module_result_document_object CHECK (jsonb_typeof(document) = 'object'),
    -- 64 KiB of canonical JSON is the limit of the sink; jsonb prints a space after each ':' and ',', so the text of a
    -- document at the limit is longer than the limit, and twice the limit is a bound that no valid document reaches
    CONSTRAINT module_result_document_size CHECK (octet_length(document::text) <= 131072)
);

CREATE INDEX module_result_module ON module_result (module_id);
