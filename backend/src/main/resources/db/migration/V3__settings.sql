-- B6: the local settings of the user (docs/api.md, "GET /settings" and "PATCH /settings").
--
-- One row, created here with the defaults of a fresh install (language "en", AI off, nothing configured), so the
-- application never has to decide between an insert and an update. The key itself is NOT in this table: it lives in
-- the key store (SecretStore) and this table holds only whether one is stored (ai_api_key_configured), which is what
-- GET /settings reports without touching the store. The checks are the limits of the contract; the last one says
-- that AI cannot be on without an address, a model and a key, so a half-written change can never turn it on.
CREATE TABLE settings (
    id                    smallint      PRIMARY KEY,
    language              text          NOT NULL,
    ai_enabled            boolean       NOT NULL,
    ai_base_url           text,
    ai_model              text,
    ai_api_key_configured boolean       NOT NULL,
    updated_at            timestamptz(3) NOT NULL,
    CONSTRAINT settings_single_row CHECK (id = 1),
    CONSTRAINT settings_language_format CHECK (language ~ '^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$' AND char_length(language) <= 35),
    CONSTRAINT settings_base_url_length CHECK (ai_base_url IS NULL OR char_length(ai_base_url) BETWEEN 1 AND 2048),
    CONSTRAINT settings_model_length CHECK (ai_model IS NULL OR char_length(ai_model) BETWEEN 1 AND 200),
    CONSTRAINT settings_ai_complete_when_enabled CHECK (
        NOT ai_enabled OR (ai_base_url IS NOT NULL AND ai_model IS NOT NULL AND ai_api_key_configured))
);

INSERT INTO settings (id, language, ai_enabled, ai_base_url, ai_model, ai_api_key_configured, updated_at)
VALUES (1, 'en', false, NULL, NULL, false, now());
