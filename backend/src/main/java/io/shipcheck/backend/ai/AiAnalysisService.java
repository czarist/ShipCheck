package io.shipcheck.backend.ai;

import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * The one entry point of the AI features: a module (or the report of a run, B9) gives a prompt built from structured
 * facts and gets an {@link AiResult}. It answers with a value for every failure, a {@code RuntimeException} of the
 * wire or of the settings included (logged by class only); an {@code Error} (out of memory, for one) propagates. It is
 * never an input of {@code analyze}: the rules of a
 * module are deterministic and work with AI off, and a feature that uses this has a result of its own when the status
 * is anything but {@link Status#OK}. The classes of the modules cannot refer to this package (the sandbox test).
 *
 * <p>Each call reads the settings again, so a change of the user applies at once. What it checks before anything is
 * sent: AI is on; the endpoint, the model and the key are there; the base URL passes {@link AiBaseUrl#check} (https,
 * or http on this machine only, no credentials in it, no metadata address). What it limits: one call in flight per
 * run and {@code maxConcurrent} in all; the prompt (facts cut, data cut, request body cut by the client); the answer
 * (control characters out, length cut, plain text only: it is shown as text and is never a path, a URL or a command
 * of the program). The cancellation of the run ends the call.
 */
@ApplicationScoped
public class AiAnalysisService {

    private static final Logger LOG = Logger.getLogger(AiAnalysisService.class);
    static final int MAX_MODEL_CHARS = 200;

    private final AiConfigProvider config;
    private final ChatClient client;
    private final AiSettings settings;
    private final PromptRenderer renderer;
    private final Semaphore slots;
    private final ConcurrentHashMap<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    @Inject
    AiAnalysisService(AiConfigProvider config, ChatClient client, AiSettings settings) {
        this(config, client, settings, new PromptRenderer(settings));
    }

    AiAnalysisService(AiConfigProvider config, ChatClient client, AiSettings settings, PromptRenderer renderer) {
        this.config = config;
        this.client = client;
        this.settings = settings;
        this.renderer = renderer;
        this.slots = new Semaphore(Math.max(1, settings.maxConcurrent()));
    }

    /**
     * @param runId the run on whose behalf the call is made: one call per run at a time
     * @param cancelled true once the run is stopping; the call is abandoned
     */
    public AiResult complete(UUID runId, AiPrompt prompt, BooleanSupplier cancelled) {
        try {
            AiConfig current = config.current();
            AiResult refusal = check(current);
            if (refusal != null) {
                return refusal;
            }
            if (cancelled.getAsBoolean()) {
                return AiResult.of(Status.UNAVAILABLE, Cause.CANCELLED);
            }
            if (inFlight.putIfAbsent(runId, Boolean.TRUE) != null) {
                return AiResult.of(Status.UNAVAILABLE, Cause.BUSY);
            }
            try {
                if (!slots.tryAcquire()) {
                    return AiResult.of(Status.UNAVAILABLE, Cause.BUSY);
                }
                try {
                    return call(current, prompt, cancelled);
                } finally {
                    slots.release();
                }
            } finally {
                inFlight.remove(runId);
            }
        } catch (RuntimeException e) {
            // the class only: a message could carry the URL, the model or something that the remote said
            LOG.warnf("AI call failed: %s", e.getClass().getName());
            return AiResult.of(Status.UNAVAILABLE, Cause.INTERNAL);
        }
    }

    /** How a preview writes the random marker of the data block, which is chosen again for every request. */
    public static final String NONCE_MARK = "<nonce>";

    /**
     * What {@link #complete} would send for this prompt now, whatever the AI settings are and without contacting any
     * server: the same rendering function, with the language of the settings (a settings failure is {@code en}). The
     * system message shows the marker of its data block as {@link #NONCE_MARK}.
     */
    public AiPreview preview(AiPrompt prompt) {
        String language = PromptRenderer.languageTag(currentLanguage());
        PromptRenderer.Rendered rendered = renderer.renderAll(prompt, language);
        return new AiPreview(
                language,
                rendered.system().replace(rendered.nonce(), NONCE_MARK),
                rendered.task(),
                rendered.facts(),
                rendered.truncated());
    }

    /** Whether a call would be made now; a failure to read the settings is reported by the call itself, as a result. */
    public AiAvailability availability() {
        try {
            AiResult refusal = check(config.current());
            if (refusal == null) {
                return AiAvailability.AVAILABLE;
            }
            return switch (refusal.status()) {
                case DISABLED -> AiAvailability.DISABLED;
                case NOT_CONFIGURED -> AiAvailability.NOT_CONFIGURED;
                // an unreadable configuration is the call's own failure, shown by the report
                default -> AiAvailability.AVAILABLE;
            };
        } catch (RuntimeException e) {
            LOG.warnf("AI settings could not be read: %s", e.getClass().getName());
            return AiAvailability.AVAILABLE;
        }
    }

    private String currentLanguage() {
        try {
            AiConfig current = config.current();
            return current == null ? null : current.language();
        } catch (RuntimeException e) {
            LOG.warnf("AI settings could not be read: %s", e.getClass().getName());
            return null;
        }
    }

    private AiResult call(AiConfig current, AiPrompt prompt, BooleanSupplier cancelled) {
        URI base = AiBaseUrl.check(current.baseUrl()).uri();
        List<ChatMessage> messages = renderer.render(prompt, current.language());
        AiResult result = client.complete(base, current.apiKey(), current.model(), messages, cancelled);
        if (!result.isOk()) {
            LOG.debugf("AI call ended: %s", result);
            return result;
        }
        String text = AiText.forOutput(result.text(), settings.maxOutputChars());
        if (text.isEmpty()) {
            return AiResult.of(Status.UNAVAILABLE, Cause.EMPTY_ANSWER);
        }
        return AiResult.ok(text);
    }

    private static AiResult check(AiConfig current) {
        if (current == null) {
            return AiResult.of(Status.UNAVAILABLE, Cause.INTERNAL);
        }
        if (!current.enabled()) {
            return AiResult.of(Status.DISABLED, Cause.DISABLED);
        }
        if (isBlank(current.baseUrl()) || isBlank(current.model()) || current.apiKey() == null) {
            return AiResult.of(Status.NOT_CONFIGURED, Cause.MISSING_SETTING);
        }
        if (current.model().length() > MAX_MODEL_CHARS || hasControl(current.model())) {
            return AiResult.of(Status.NOT_CONFIGURED, Cause.MISSING_SETTING);
        }
        return switch (AiBaseUrl.check(current.baseUrl()).problem()) {
            case NONE -> null;
            case INVALID -> AiResult.of(Status.NOT_CONFIGURED, Cause.URL_INVALID);
            case INSECURE -> AiResult.of(Status.NOT_CONFIGURED, Cause.URL_INSECURE);
            case UNSAFE -> AiResult.of(Status.NOT_CONFIGURED, Cause.URL_UNSAFE);
        };
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** A model name with a control character, a lone surrogate, an invisible or a bidirectional control is not a name. */
    private static boolean hasControl(String value) {
        return value.codePoints().anyMatch(AiText::isBad);
    }
}
