package io.shipcheck.backend.modules.build_integrity;

import java.util.List;
import java.util.Set;

/**
 * A manifest that was read and found valid (docs/manifest.md, 3). It is a small model bounded by the limits of the
 * format: at most 100000 expected files, 500000 references in all and 64 groups.
 *
 * @param prefix the directory of the manifest within the input: {@code ""} or {@code Starfall-0.3.1/}
 * @param report {@code unexpected.report}
 * @param ignore {@code unexpected.ignore}, paths relative to the build root
 */
record Manifest(String prefix, Build build, boolean report, List<String> ignore, List<ExpectedFile> files, Set<String> groups) {

    /** The labels of the build; each is {@code null} when the manifest does not say it. */
    record Build(String name, String version, String platform) {}

    /**
     * One expected file.
     *
     * @param size the declared size, or {@code null}
     * @param sha256 the declared hash, 64 lowercase hexadecimal characters, or {@code null}
     * @param group never {@code null}: {@code default} when the manifest says none
     */
    record ExpectedFile(
            String path,
            Long size,
            String sha256,
            boolean required,
            boolean critical,
            String group,
            List<String> references) {}
}
