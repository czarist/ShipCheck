package io.shipcheck.backend.ai;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;

/**
 * The configuration properties {@code shipcheck.ai.*}: the timeouts and the caps of a call. They are settings of the
 * backend, set with a system property or in {@code application.properties}, and not among the supported environment
 * variables of {@code DECISIONS.md} #23 (SmallRye Config also reads a variable of the mapped name, such as
 * {@code SHIPCHECK_AI_MAX_TOKENS}; it works today and is not supported). What the user sets in the application
 * (the endpoint, the model, the key, on or off) is not here: it comes from {@link AiConfigProvider}.
 */
@ConfigMapping(prefix = "shipcheck.ai")
public interface AiSettings {

    /** The longest the connection to the endpoint may take to open. */
    @WithDefault("5s")
    Duration connectTimeout();

    /** The longest the endpoint may take to start its answer (the status line and the headers) after the request. */
    @WithDefault("30s")
    Duration readTimeout();

    /** The longest the whole call may take, retry and the reading of the answer included. */
    @WithDefault("60s")
    Duration totalTimeout();

    /** The longest answer body that is read; a longer one ends the call. */
    @WithDefault("262144")
    int maxResponseBytes();

    /**
     * The longest request body that is sent; a longer prompt is refused before anything is sent. The default holds the
     * worst case of the default prompt caps: {@code max-data-chars} of 12000 characters of three-byte text, an
     * instruction of 2000 such characters and the system message come to about 44 KB, so 64 KiB leaves room
     * ({@code ai/PromptRendererTest} builds those cases). Raising a prompt cap without this one only makes a long prompt
     * refused, never sent cut.
     */
    @WithDefault("65536")
    int maxRequestBytes();

    /** {@code max_tokens} of the request: how long an answer may be. */
    @WithDefault("800")
    int maxTokens();

    /** The longest answer text that is kept, in characters; the rest is cut. */
    @WithDefault("4000")
    int maxOutputChars();

    /** The longest text of one fact of a prompt, in characters; the rest is cut. */
    @WithDefault("500")
    int maxValueChars();

    /** The most facts of one prompt; the rest is dropped. */
    @WithDefault("50")
    int maxFacts();

    /** The longest data block of a prompt, in characters; facts that do not fit are dropped. */
    @WithDefault("12000")
    int maxDataChars();

    /** The pause before the one retry of a 429 or 5xx answer, with a random jitter of plus or minus half of it. */
    @WithDefault("500ms")
    Duration retryDelay();

    /** The most calls in flight at once, for all runs; the next one is unavailable until one ends. */
    @WithDefault("2")
    int maxConcurrent();
}
