package io.shipcheck.backend.ai;

import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * A fake of the wire that tests outside the {@code ai} package can use (the real seam, {@code ChatClient}, is package
 * private): it records every request exactly as the service sent it, and answers what the test scripted. It never opens a
 * socket. A scripted answer may block, and may read {@link Sent#cancelled()}, so that a test can delete a run or stop a
 * worker while a call is in flight.
 */
public final class FakeWire implements ChatClient {

    /** One request as the wire got it: the two messages, the model, the base URL and the key (in clear, for a test only). */
    public record Sent(String system, String user, String model, String baseUrl, String key, BooleanSupplier cancelled) {}

    private static final Function<Sent, AiResult> NOT_SCRIPTED =
            sent -> AiResult.of(AiResult.Status.UNAVAILABLE, AiResult.Cause.NETWORK);

    private final List<Sent> calls = new CopyOnWriteArrayList<>();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger mostActive = new AtomicInteger();
    private volatile Function<Sent, AiResult> script = NOT_SCRIPTED;

    /** Forgets the calls and the script: a call that was not scripted is {@code UNAVAILABLE/NETWORK}. */
    public void reset() {
        calls.clear();
        active.set(0);
        mostActive.set(0);
        script = NOT_SCRIPTED;
    }

    /** Every call answers this text. */
    public void answer(String text) {
        script = sent -> AiResult.ok(text);
    }

    /** Every call answers this result. */
    public void answer(AiResult result) {
        script = sent -> result;
    }

    /** Every call is answered by {@code function}. */
    public void script(Function<Sent, AiResult> function) {
        script = function;
    }

    /** The requests so far, in order. */
    public List<Sent> calls() {
        return List.copyOf(calls);
    }

    /** The most calls that were in flight at the same moment since the last reset. */
    public int mostActive() {
        return mostActive.get();
    }

    @Override
    public AiResult complete(URI baseUrl, AiSecret key, String model, List<ChatMessage> messages, BooleanSupplier cancelled) {
        Sent sent = new Sent(
                messages.get(0).content(), messages.get(1).content(), model, baseUrl.toString(), key.reveal(), cancelled);
        calls.add(sent);
        mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
        try {
            return script.apply(sent);
        } finally {
            active.decrementAndGet();
        }
    }
}
