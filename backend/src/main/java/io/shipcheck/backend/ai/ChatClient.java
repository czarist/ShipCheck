package io.shipcheck.backend.ai;

import java.net.URI;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The wire of one chat completions call, behind a seam: {@link HttpChatClient} is the real one, and every test of the
 * service uses a fake, so no test of it touches the network. It answers with an {@link AiResult} for every failure it
 * knows; the service catches the {@code RuntimeException} of one it does not.
 */
interface ChatClient {

    /**
     * @param baseUrl a base URL that passed {@link AiBaseUrl#check}
     * @param cancelled true once the caller gave up (the run is stopping): the call ends as soon as it can
     * @return {@link AiResult.Status#OK} with the raw text of the first choice, or why there is none
     */
    AiResult complete(URI baseUrl, AiSecret key, String model, List<ChatMessage> messages, BooleanSupplier cancelled);
}
