package io.shipcheck.backend.module;

/** One file of the inventory: the path relative to the input root with {@code /} separators, and its size. */
public record FileEntry(String path, long sizeBytes) {}
