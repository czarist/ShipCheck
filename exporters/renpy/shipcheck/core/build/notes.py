"""What a build run says besides its refusals (docs/exporters.md 3, "What the exporter says it did"): one counted note per code,
with the first value of its parameter. A stream of equal notes (a million links) costs one entry. Each is
{"code", "count", ...its parameter}."""


class Notes:
    def __init__(self):
        self._entries = {}

    def note(self, code, name="", value=""):
        if code in self._entries:
            self._entries[code]["count"] += 1
            return
        entry = {"code": code, "count": 1}
        if name != "":
            entry[name] = value
        self._entries[code] = entry

    def all(self):
        """Every note, in the order each code was first seen."""
        return list(self._entries.values())
