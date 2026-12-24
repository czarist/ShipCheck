"""Live resident memory from the text of `/proc/self/statm` (docs/exporters.md 14.11 item 7): the second field is the resident
set in pages. The seam reads the file and gives the text and the page size; the core only parses, so it is tested on every host.
Python's `resource.getrusage` is a peak, not a live value, and is not used."""

MAX_DIGITS = 15


def resident_bytes(statm, page_size):
    """The resident bytes, or -1 when the text is not what Linux writes (no second field, not decimal digits, too long) or the
    page size is not a positive int."""
    if type(statm) is not str or type(page_size) is not int or page_size < 1:
        return -1
    fields = statm.split()
    if len(fields) < 2:
        return -1
    pages = fields[1]
    if not (pages.isascii() and pages.isdigit()) or len(pages) > MAX_DIGITS:
        return -1
    return int(pages) * page_size
