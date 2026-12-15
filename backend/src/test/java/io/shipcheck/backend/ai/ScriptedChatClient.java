package io.shipcheck.backend.ai;

import io.quarkus.arc.Unremovable;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;
import java.net.URI;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The wire of the AI service in the tests of the whole application: it replaces the HTTP client (an alternative of the
 * bean, so no test of the application can reach the network) and hands every call to {@link #WIRE}, which a test resets
 * and scripts. The state is static because the application creates its own instance.
 */
@Alternative
@Priority(100)
@Unremovable
@ApplicationScoped
public class ScriptedChatClient implements ChatClient {

    /** The one fake behind the bean of the application. */
    public static final FakeWire WIRE = new FakeWire();

    @Override
    public AiResult complete(URI baseUrl, AiSecret key, String model, List<ChatMessage> messages, BooleanSupplier cancelled) {
        return WIRE.complete(baseUrl, key, model, messages, cancelled);
    }
}
