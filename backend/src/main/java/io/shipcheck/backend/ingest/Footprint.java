package io.shipcheck.backend.ingest;

/**
 * What an ingestion held in memory at its peak, so a test can prove that the memory of a walk does not grow
 * with the number of entries: the names of the largest directory chunk, the largest batch of artifacts waiting
 * to be stored, the findings kept by the sink, and the case-folded names remembered to find duplicates (a
 * 16-byte digest each, and never more than the entry limit).
 *
 * @param largestListing most names of one directory held at once
 * @param largestBatch most artifacts waiting for their transaction
 * @param namesRemembered digests of entry names kept to find duplicates
 */
public record Footprint(int largestListing, int largestBatch, long namesRemembered) {}
