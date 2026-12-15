-- B9: the AI report of a module in a run (docs/api.md, "POST /runs/{runId}/modules/{moduleId}/ai-report";
-- docs/manifest.md, section 6).
--
-- One row per run and module, replaced by a new report. The row belongs to the module's row in the run (`run_module`),
-- so a report of a module that took no part cannot exist, and deleting the run (or its project) deletes the report:
-- that is how a delete stops a pending one (the worker finds no row and drops its answer).
--
-- `status` is what the API says: `pending` (waiting for its turn or being written), `ready` (the plain text answer is in
-- `answer`) or `failed` (`failure_status` and `failure_cause` are the stable lower case codes of the AI service, or
-- `interrupted` with no cause when the backend stopped while the report was pending). The shape of each status is a
-- constraint, so a half written row cannot exist. `ticket` is the place in the queue: the worker takes the pending row
-- with the smallest one, and a new request takes the next number, so reports are written in the order requested.
--
-- The answer is the model's text, cleaned and cut by the AI service (at most 4000 characters, the contract's limit); it
-- is never rendered as anything but text. Nothing here holds a key, a prompt or a path.
CREATE SEQUENCE ai_report_ticket;

CREATE TABLE ai_report (
    run_id          uuid        NOT NULL,
    module_id       text        NOT NULL,
    ticket          bigint      NOT NULL DEFAULT nextval('ai_report_ticket'),
    instruction_id  text        NOT NULL,
    status          text        NOT NULL,
    language        text        NOT NULL,
    created_at      timestamptz NOT NULL,
    finished_at     timestamptz,
    answer          text,
    failure_status  text,
    failure_cause   text,
    facts_sent      integer     NOT NULL,
    facts_truncated boolean     NOT NULL,
    PRIMARY KEY (run_id, module_id),
    CONSTRAINT ai_report_run_module FOREIGN KEY (run_id, module_id)
        REFERENCES run_module (run_id, module_id) ON DELETE CASCADE,
    CONSTRAINT ai_report_instruction_id_format CHECK (
        char_length(instruction_id) <= 100 AND instruction_id ~ '^[a-z][a-z0-9_]*\.[a-z][a-z0-9_]*/[1-9][0-9]*$'),
    CONSTRAINT ai_report_status_known CHECK (status IN ('pending', 'ready', 'failed')),
    CONSTRAINT ai_report_language_known CHECK (language IN ('en', 'pt-BR')),
    CONSTRAINT ai_report_facts_sent CHECK (facts_sent BETWEEN 0 AND 50),
    CONSTRAINT ai_report_failure_status_known CHECK (
        failure_status IS NULL
        OR failure_status IN ('disabled', 'not_configured', 'unavailable', 'refused', 'timeout', 'interrupted')),
    CONSTRAINT ai_report_failure_cause_known CHECK (
        failure_cause IS NULL OR failure_cause IN (
            'disabled', 'missing_setting', 'url_invalid', 'url_insecure', 'url_unsafe', 'request_too_large', 'redirect',
            'http_client_error', 'http_server_error', 'rate_limited', 'network', 'dns', 'bad_content_type',
            'bad_encoding', 'response_too_large', 'bad_json', 'empty_answer', 'cancelled', 'busy', 'connect_timeout',
            'read_timeout', 'total_timeout', 'internal')),
    -- an interrupted report has no cause, every other failure has one
    CONSTRAINT ai_report_cause_of_failure CHECK (
        failure_status IS NULL OR (failure_status = 'interrupted') = (failure_cause IS NULL)),
    CONSTRAINT ai_report_pending_shape CHECK (
        status <> 'pending'
        OR (finished_at IS NULL AND answer IS NULL AND failure_status IS NULL AND failure_cause IS NULL)),
    CONSTRAINT ai_report_ready_shape CHECK (
        status <> 'ready'
        OR (finished_at IS NOT NULL AND answer IS NOT NULL AND char_length(answer) BETWEEN 1 AND 4000
            AND failure_status IS NULL AND failure_cause IS NULL)),
    CONSTRAINT ai_report_failed_shape CHECK (
        status <> 'failed' OR (finished_at IS NOT NULL AND answer IS NULL AND failure_status IS NOT NULL))
);

-- the queue: the pending rows in the order requested
CREATE INDEX ai_report_queue ON ai_report (ticket) WHERE status = 'pending';
