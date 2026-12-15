package io.shipcheck.backend.ai;

/** One message of a chat completions request; {@code role} is {@code system} or {@code user}. */
record ChatMessage(String role, String content) {}
