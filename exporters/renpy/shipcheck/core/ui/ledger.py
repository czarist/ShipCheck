"""What a UI run says besides its refusals (docs/exporters.md 3, "What the exporter says it did"): one counted entry per code
and key, with the parameters of the first occurrence. A screen of ten thousand unmarked nodes costs one entry per class. Each
entry is {"code", "count", ...the parameters of its first occurrence}. The twin of the Godot core's ui/ledger.gd."""


class Ledger:
    def __init__(self):
        self._entries = {}

    def add(self, code, key, params):
        at = code + "|" + key
        if at in self._entries:
            self._entries[at]["count"] += 1
            return
        entry = {"code": code, "count": 1}
        entry.update(params)
        self._entries[at] = entry

    def all(self):
        """Every entry, in the order each was first seen."""
        return list(self._entries.values())
