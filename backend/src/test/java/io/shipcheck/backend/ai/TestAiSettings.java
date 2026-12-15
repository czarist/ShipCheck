package io.shipcheck.backend.ai;

import java.time.Duration;

/** {@link AiSettings} with the defaults of the application, and a copy-with for the value that a test changes. */
record TestAiSettings(
        Duration connectTimeout,
        Duration readTimeout,
        Duration totalTimeout,
        int maxResponseBytes,
        int maxRequestBytes,
        int maxTokens,
        int maxOutputChars,
        int maxValueChars,
        int maxFacts,
        int maxDataChars,
        Duration retryDelay,
        int maxConcurrent)
        implements AiSettings {

    static TestAiSettings defaults() {
        return new TestAiSettings(
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                Duration.ofSeconds(60),
                262144,
                65536,
                800,
                4000,
                500,
                50,
                12000,
                Duration.ofMillis(500),
                2);
    }

    TestAiSettings withTimeouts(Duration connect, Duration read, Duration total) {
        return new TestAiSettings(
                connect, read, total, maxResponseBytes, maxRequestBytes, maxTokens, maxOutputChars, maxValueChars, maxFacts,
                maxDataChars, retryDelay, maxConcurrent);
    }

    TestAiSettings withResponseBytes(int bytes) {
        return new TestAiSettings(
                connectTimeout, readTimeout, totalTimeout, bytes, maxRequestBytes, maxTokens, maxOutputChars, maxValueChars,
                maxFacts, maxDataChars, retryDelay, maxConcurrent);
    }

    TestAiSettings withRequestBytes(int bytes) {
        return new TestAiSettings(
                connectTimeout, readTimeout, totalTimeout, maxResponseBytes, bytes, maxTokens, maxOutputChars, maxValueChars,
                maxFacts, maxDataChars, retryDelay, maxConcurrent);
    }

    TestAiSettings withOutputChars(int chars) {
        return new TestAiSettings(
                connectTimeout, readTimeout, totalTimeout, maxResponseBytes, maxRequestBytes, maxTokens, chars, maxValueChars,
                maxFacts, maxDataChars, retryDelay, maxConcurrent);
    }

    TestAiSettings withPromptCaps(int valueChars, int facts, int dataChars) {
        return new TestAiSettings(
                connectTimeout, readTimeout, totalTimeout, maxResponseBytes, maxRequestBytes, maxTokens, maxOutputChars,
                valueChars, facts, dataChars, retryDelay, maxConcurrent);
    }

    TestAiSettings withRetryDelay(Duration delay) {
        return new TestAiSettings(
                connectTimeout, readTimeout, totalTimeout, maxResponseBytes, maxRequestBytes, maxTokens, maxOutputChars,
                maxValueChars, maxFacts, maxDataChars, delay, maxConcurrent);
    }

    TestAiSettings withMaxConcurrent(int concurrent) {
        return new TestAiSettings(
                connectTimeout, readTimeout, totalTimeout, maxResponseBytes, maxRequestBytes, maxTokens, maxOutputChars,
                maxValueChars, maxFacts, maxDataChars, retryDelay, concurrent);
    }
}
