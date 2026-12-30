"""The model is plain data with the format's member names (docs/exporters.md 4.1): dicts, lists, str, bool and int. A number is
always an `int`, and a `bool` is never a number: every check says `type(x) is int`, never `isinstance` (docs/exporters.md 14.4).
The shipped core reads no JSON (14.4): the reader that turns the conformance vectors into models is the tests' own, and it
refuses a float and a repeated member."""

MAX_SAFE = 9007199254740991


def copy(value):
    """A deep copy of a model (dicts, lists, scalars). For a model a validator accepted, which holds nothing else and no cycle."""
    if type(value) is dict:
        return {key: copy(item) for key, item in value.items()}
    if type(value) is list:
        return [copy(item) for item in value]
    return value
