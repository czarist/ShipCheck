package io.shipcheck.backend.ingest;

import java.io.IOException;

/**
 * The archive does not follow the zip format (a truncated or lying central directory, a bad local header, data that
 * does not inflate). The message names the defect, never a path or a name from the archive.
 */
final class ZipFormatException extends IOException {

    ZipFormatException(String defect) {
        super(defect);
    }
}
