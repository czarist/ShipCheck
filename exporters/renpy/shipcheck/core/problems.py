"""The problems a validator finds in one model (docs/exporters.md 4.1): each is the stable code
`exporter.model_invalid` with the format's own problem name (`invalid_value`, `too_many_items`, ...) and an RFC 6901
pointer into the model. Bounded like the backend's reader: at most 20, then one `more_problems` with pointer "" and
nothing more, so a model with a million bad rows costs no memory."""

CODE = "exporter.model_invalid"
MAX = 20
POINTER_MAX = 128


class Problems:
    def __init__(self):
        self.items = []
        self.full = False

    def add(self, problem, pointer):
        if self.full:
            return
        if len(self.items) == MAX:
            self.items.append({"code": CODE, "problem": "more_problems", "pointer": ""})
            self.full = True
            return
        self.items.append({"code": CODE, "problem": problem, "pointer": pointer[:POINTER_MAX]})

    def ok(self):
        return not self.items


def at(base, key):
    """The pointer of `key` under `base`, escaped as RFC 6901 says (`~` is `~0`, `/` is `~1`)."""
    try:
        text = str(key)
    except ValueError:
        return base  # an integer too long to write (Python's 4300 digit limit): name the container instead
    return base + "/" + text.replace("~", "~0").replace("/", "~1")
