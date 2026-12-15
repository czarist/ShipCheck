-- B3: the core data model (docs/api.md "Resources", docs/module-interface.md "Persistence").
--
-- project 1 -- n analysis_run 1 -- n artifact
--                             1 -- n finding
--                             1 -- n run_module n -- 1 module
--
-- Ids are UUID version 7 assigned by the application (never reused, opaque). Timestamps have
-- millisecond precision, the precision of the API. Text that comes from an analyzed file (paths) and
-- codes are compared by code point: COLLATE "C" on UTF-8 is byte order, which is code point order,
-- so the sort orders of docs/api.md ("Lists") are index orders. Deleting a project or a run deletes
-- what it owns (ON DELETE CASCADE).
--
-- A path may have 1024 code points, up to 4096 bytes in UTF-8, and a btree entry holds about 2.7 KB, so
-- no index has a whole path in it. Uniqueness is a digest of the path (path_digest, SHA-256 of the UTF-8
-- bytes, so two different paths never share it) and ordering is the first 256 code points of the path
-- (left(path, 256), at most 1 KB); the paths that share those 256 code points are put in order by the query
-- (an incremental sort of the few rows of one group, see the repositories). Both rely on the database
-- encoding being UTF-8: left() counts characters and path_digest hashes the UTF-8 bytes, so the database
-- must be created with encoding UTF8 (Flyway runs on a database that exists; the embedded PostgreSQL of B12
-- is initialized with it). The block below makes that a rule instead of a convention: on another encoding
-- the migration stops here, before anything is created, and says which encoding it found.
DO $guard$
DECLARE
    found_encoding text := pg_encoding_to_char((SELECT encoding FROM pg_database WHERE datname = current_database()));
BEGIN
    IF found_encoding <> 'UTF8' THEN
        RAISE EXCEPTION 'ShipCheck needs a database with encoding UTF8, this one has %', found_encoding
            USING HINT = 'Create the database with ENCODING ''UTF8'' (docs/module-interface.md, Persistence).';
    END IF;
END
$guard$;

-- The digest of a path: the bytes of its UTF-8 form, hashed. It is declared IMMUTABLE (an index expression
-- must be) although convert_to() is only STABLE in general: the conversion of a UTF-8 text to UTF-8 is the
-- identity and does not depend on anything that changes. It uses only objects of pg_catalog, so it runs
-- the same under the safe search_path of the maintenance commands.
CREATE FUNCTION path_digest(path text) RETURNS bytea
    LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
    RETURN sha256(convert_to(path, 'UTF8'));

CREATE TABLE module (
    id         text          PRIMARY KEY,
    version    text          NOT NULL,
    state      text          NOT NULL,
    updated_at timestamptz(3) NOT NULL,
    CONSTRAINT module_id_format CHECK (id ~ '^[a-z][a-z0-9_]{0,39}$'),
    CONSTRAINT module_version_format CHECK (version ~ '^[0-9]+\.[0-9]+\.[0-9]+$'),
    CONSTRAINT module_state_known CHECK (state IN ('ready', 'unavailable'))
);

CREATE TABLE project (
    id         uuid          PRIMARY KEY,
    name       text COLLATE "C" NOT NULL,
    created_at timestamptz(3) NOT NULL,
    CONSTRAINT project_name_length CHECK (char_length(name) BETWEEN 1 AND 120)
);

CREATE TABLE analysis_run (
    id          uuid          PRIMARY KEY,
    project_id  uuid          NOT NULL REFERENCES project (id) ON DELETE CASCADE,
    status      text          NOT NULL,
    phase       text,
    input_kind  text          NOT NULL,
    input_path  text          NOT NULL,
    engine      text,
    created_at  timestamptz(3) NOT NULL,
    started_at  timestamptz(3),
    finished_at timestamptz(3),
    CONSTRAINT run_status_known CHECK (status IN ('queued', 'running', 'completed', 'failed')),
    CONSTRAINT run_phase_known CHECK (phase IS NULL OR phase IN ('ingesting', 'analyzing')),
    CONSTRAINT run_input_kind_known CHECK (input_kind IN ('folder', 'zip')),
    CONSTRAINT run_input_path_length CHECK (char_length(input_path) BETWEEN 1 AND 4096),
    CONSTRAINT run_engine_format CHECK (engine IS NULL OR engine ~ '^[a-z][a-z0-9_]{0,39}$'),
    -- the lifecycle of docs/api.md ("Run lifecycle"), as table rules
    CONSTRAINT run_phase_only_while_running CHECK ((status = 'running') = (phase IS NOT NULL)),
    CONSTRAINT run_queued_has_no_times CHECK (status <> 'queued' OR (started_at IS NULL AND finished_at IS NULL)),
    CONSTRAINT run_running_has_started CHECK (status <> 'running' OR (started_at IS NOT NULL AND finished_at IS NULL)),
    CONSTRAINT run_completed_has_started CHECK (status <> 'completed' OR started_at IS NOT NULL),
    CONSTRAINT run_finished_only_when_terminal CHECK ((status IN ('completed', 'failed')) = (finished_at IS NOT NULL))
);

-- Runs of a project, newest first, ties by id (GET /projects/{projectId}/runs, lastRun, delete checks).
CREATE INDEX analysis_run_project_created ON analysis_run (project_id, created_at DESC, id);
-- The worker's claim and the recovery at start (B4) look at active runs only.
CREATE INDEX analysis_run_active ON analysis_run (status) WHERE status IN ('queued', 'running');
CREATE INDEX analysis_run_queue ON analysis_run (created_at, id) WHERE status = 'queued';

-- Project lists: -createdAt (default), name; ties by id.
CREATE INDEX project_created ON project (created_at DESC, id);
CREATE INDEX project_name ON project (name, id);

CREATE TABLE run_module (
    run_id    uuid    NOT NULL REFERENCES analysis_run (id) ON DELETE CASCADE,
    ordinal   integer NOT NULL,
    module_id text    NOT NULL REFERENCES module (id),
    version   text    NOT NULL,
    status    text    NOT NULL,
    PRIMARY KEY (run_id, ordinal),
    CONSTRAINT run_module_once UNIQUE (run_id, module_id),
    CONSTRAINT run_module_ordinal CHECK (ordinal >= 0),
    CONSTRAINT run_module_version_format CHECK (version ~ '^[0-9]+\.[0-9]+\.[0-9]+$'),
    CONSTRAINT run_module_status_known CHECK (status IN ('running', 'completed', 'skipped', 'failed'))
);

CREATE INDEX run_module_module ON run_module (module_id);

CREATE TABLE artifact (
    id         uuid   PRIMARY KEY,
    run_id     uuid   NOT NULL REFERENCES analysis_run (id) ON DELETE CASCADE,
    path       text COLLATE "C" NOT NULL,
    size_bytes bigint NOT NULL,
    CONSTRAINT artifact_path_length CHECK (char_length(path) BETWEEN 1 AND 1024),
    CONSTRAINT artifact_size_not_negative CHECK (size_bytes >= 0)
);

-- One artifact per path in a run. The same index is the order of `sort=path` and `sort=-path`: the 256-code-point
-- key comes first and the digest after it only makes the entry unique (left(path, 256) is a function of the path,
-- so (run, left, digest) is unique exactly when (run, digest) is).
CREATE UNIQUE INDEX artifact_path_once ON artifact (run_id, left(path, 256), path_digest(path));

-- sort=sizeBytes and sort=-sizeBytes, ties by id ascending in both directions.
CREATE INDEX artifact_run_size ON artifact (run_id, size_bytes, id);
CREATE INDEX artifact_run_size_desc ON artifact (run_id, size_bytes DESC, id);

CREATE TABLE finding (
    id            uuid     PRIMARY KEY,
    run_id        uuid     NOT NULL REFERENCES analysis_run (id) ON DELETE CASCADE,
    module_id     text     NOT NULL REFERENCES module (id),
    code          text COLLATE "C" NOT NULL,
    severity      text     NOT NULL,
    -- most severe first is rank 4; kept in the row so the sort is an index order
    severity_rank smallint GENERATED ALWAYS AS (
        CASE severity WHEN 'critical' THEN 4 WHEN 'high' THEN 3 WHEN 'medium' THEN 2 WHEN 'low' THEN 1 ELSE 0 END
    ) STORED,
    params        jsonb    NOT NULL DEFAULT '{}'::jsonb,
    path          text COLLATE "C",
    line          integer,
    excerpt       text,
    CONSTRAINT finding_code_format CHECK (
        char_length(code) <= 100 AND code ~ '^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){1,2}$'),
    CONSTRAINT finding_code_in_namespace CHECK (starts_with(code, module_id || '.')),
    CONSTRAINT finding_severity_known CHECK (severity IN ('critical', 'high', 'medium', 'low', 'info')),
    CONSTRAINT finding_params_object CHECK (jsonb_typeof(params) = 'object'),
    -- an empty path is allowed: core.entry_skipped names an entry as found, and that can be empty
    CONSTRAINT finding_path_length CHECK (path IS NULL OR char_length(path) <= 1024),
    CONSTRAINT finding_line_from_one CHECK (line IS NULL OR line >= 1),
    CONSTRAINT finding_excerpt_length CHECK (excerpt IS NULL OR char_length(excerpt) <= 500)
);

-- sort=-severity (the default): critical first, then code, path (missing first), line (missing first), id.
-- The index goes as far as the 256-code-point key of the path; the rest of the order (the whole path, line, id)
-- is an incremental sort inside each group of equal keys.
CREATE INDEX finding_run_severity_desc ON finding (
    run_id, severity_rank DESC, code, left(path, 256) NULLS FIRST);
-- sort=severity: the same tail with the least severe first.
CREATE INDEX finding_run_severity_asc ON finding (
    run_id, severity_rank, code, left(path, 256) NULLS FIRST);
-- sort=code, -code, and the filter on code.
CREATE INDEX finding_run_code ON finding (run_id, code, id);
CREATE INDEX finding_run_code_desc ON finding (run_id, code DESC, id);
-- the filter on moduleId, and the per-module counts of a run.
CREATE INDEX finding_run_module ON finding (run_id, module_id, id);
-- sort=path (missing first) and sort=-path (missing last): the 256-code-point key, then the whole path and id by sort.
CREATE INDEX finding_run_path ON finding (run_id, left(path, 256) NULLS FIRST);
CREATE INDEX finding_run_path_desc ON finding (run_id, left(path, 256) DESC NULLS LAST);
CREATE INDEX finding_module ON finding (module_id);
