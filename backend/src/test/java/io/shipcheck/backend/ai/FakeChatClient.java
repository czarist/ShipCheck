package io.shipcheck.backend.ai;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** The fake of the wire: records what it was asked and answers what the test says. It never opens a socket. */
final class FakeChatClient implements ChatClient {

    record Call(URI baseUrl, AiSecret key, String model, List<ChatMessage> messages) {}

    final List<Call> calls = new CopyOnWriteArrayList<>();
    Supplier<AiResult> answer = () -> AiResult.ok("fine");

    static FakeChatClient answering(String text) {
        FakeChatClient fake = new FakeChatClient();
        fake.answer = () -> AiResult.ok(text);
        return fake;
    }

    static FakeChatClient answering(AiResult result) {
        FakeChatClient fake = new FakeChatClient();
        fake.answer = () -> result;
        return fake;
    }

    @Override
    public AiResult complete(URI baseUrl, AiSecret key, String model, List<ChatMessage> messages, BooleanSupplier cancelled) {
        calls.add(new Call(baseUrl, key, model, new ArrayList<>(messages)));
        return answer.get();
    }
}
