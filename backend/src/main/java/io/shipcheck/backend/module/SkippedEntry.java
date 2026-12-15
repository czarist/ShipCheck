package io.shipcheck.backend.module;

/**
 * An entry that the ingestion did not read and recorded in {@code core.entry_skipped}: its name as found (sanitized,
 * at most 1024 code points; it is not an inventory path and may be a folder) and the {@code skipReason} of
 * docs/api.md. Entries whose name the core does not keep ({@code absolute_path}, {@code path_traversal}) are not listed.
 */
public record SkippedEntry(String path, String reason) {}
