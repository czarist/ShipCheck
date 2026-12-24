"""Reading the conformance vectors of exporters/conformance (docs/exporters.md 4.4), engine-free JSON that every tree reads the
same way: the index, the pins printed in the format documents, the document -> model conversion, and the patch operations of
the invalid cases. No `unittest` import: the same module runs on CPython 3.12.8 (level 1) and on the interpreter inside the
Ren'Py SDK (level 2), whose standard library has none.

The reader is strict where Python's `json` is not (docs/exporters.md 14.4): a number with a fraction or an exponent, `NaN`,
`Infinity` and a repeated key are refused, so a vector that says `1.0` or names a member twice fails the test instead of
being read as something else."""

import json
import os
import re

REPO = os.environ.get("SHIPCHECK_REPO", "/repo")
ROOT = REPO + "/exporters/conformance"
DOCS = REPO


class Refused(ValueError):
    pass


def _no_float(text):
    raise Refused("a number with a fraction or an exponent: " + text)


def _no_constant(text):
    raise Refused("not a JSON number: " + text)


def _no_duplicates(pairs):
    seen = {}
    for key, value in pairs:
        if key in seen:
            raise Refused("the member " + key + " appears twice")
        seen[key] = value
    return seen


def parse(text, floats=False):
    """The value of a JSON text, every number an int, no repeated member. `floats` lets a number with a fraction through as a
    Python `float`: the invalid cases hold some on purpose, to show that the validator calls them `wrong_type`."""
    if floats:
        return json.loads(text, parse_constant=_no_constant, object_pairs_hook=_no_duplicates)
    return json.loads(text, parse_float=_no_float, parse_constant=_no_constant, object_pairs_hook=_no_duplicates)


def read_text(path):
    with open(path, "rb") as stream:
        return stream.read().decode("utf-8")


def read_bytes(path):
    with open(path, "rb") as stream:
        return stream.read()


def load_json(path, floats=False):
    return parse(read_text(path), floats)


def index():
    return load_json(ROOT + "/vectors.json")


def printed(document, pin):
    """The size and SHA-256 that the format document prints for a vector: {"size", "sha256", "matches": 1} or {"matches": n}.
    `pin` is {"table": "<file name>"} (a row `| `<file>` ... | size | `sha` |`, docs/input-sequence.md 8.2) or
    {"profile": "<name>"} (the sentence "`<name>` **<size> bytes**, `<sha>`" of the other four)."""
    text = read_text(DOCS + "/" + document)
    if "table" in pin:
        pattern = "\\| `" + re.escape(pin["table"]) + "`[^|]*\\| (\\d+) \\| `([0-9a-f]{64})` \\|"
    else:
        pattern = "`" + re.escape(pin["profile"]) + "` \\*\\*(\\d+) bytes\\*\\*, `([0-9a-f]{64})`"
    found = re.findall(pattern, text)
    if len(found) != 1:
        return {"matches": len(found)}
    return {"size": int(found[0][0]), "sha256": found[0][1], "matches": 1}


def json_block(document, heading):
    """The JSON block that follows `heading` in a document (the manifest of docs/manifest.md 8.2)."""
    text = read_text(DOCS + "/" + document)
    start = text.find(heading)
    opening = text.find("```json\n", start)
    closing = text.find("\n```", opening + 8)
    if start < 0 or opening < 0 or closing < 0:
        return ""
    return text[opening + 8:closing]


def document_to_model(format_id, text):
    """A parsed document as a model: `format` and `formatVersion` dropped (the writer adds them), and for the input sequence
    each decimal `v` turned into its count of millionths, by text (docs/input-sequence.md 3.1)."""
    if format_id == "input_sequence":
        text = millionths_text(text)
    model = parse(text)
    model.pop("format", None)
    model.pop("formatVersion", None)
    return model


def millionths_text(text):
    """Rewrites each row `[t,d,c,v]` of a recording so that `v` is an integer count of millionths."""
    rows = re.compile("\\[(\\d+),(\\d+),(\\d+),(-?)(\\d+)(?:\\.(\\d+))?\\]")

    def convert(found):
        fraction = found.group(6) or ""
        micro = int(found.group(5)) * 1000000 + int(fraction.ljust(6, "0"))
        sign = "-" if found.group(4) == "-" and micro != 0 else ""
        return "[%s,%s,%s,%s%d]" % (found.group(1), found.group(2), found.group(3), sign, micro)

    return rows.sub(convert, text)


def patched(base, case):
    """Applies the operations of an invalid case, in order, to a deep copy of `base`. `ops` is a list of:
      ["set", pointer, value]                 sets a member or an item (an index equal to the size appends)
      ["remove", pointer]                     removes a member or an item
      ["fill", pointer, count, item, vary]    the array at pointer becomes `count` copies of `item`; `vary` is an optional
                                              list of [key, step]: an int step adds `step * i` to item[key]; "suffix"
                                              appends the copy's number i; "previous" appends i - 1 and removes the key
                                              from copy 0. The key "" is the item itself (an array of strings)."""
    model = _deep(base)
    for op in case.get("ops", []):
        if op[0] == "set":
            model = _set_at(model, _tokens(op[1]), op[2])
        elif op[0] == "remove":
            tokens = _tokens(op[1])
            parent = _node_at(model, tokens[:-1])
            if type(parent) is dict:
                parent.pop(tokens[-1], None)
            else:
                del parent[int(tokens[-1])]
        else:
            model = _set_at(model, _tokens(op[1]), _copies(op[2], op[3], op[4] if len(op) > 4 else []))
    return model


def _deep(value):
    if type(value) is dict:
        return {key: _deep(item) for key, item in value.items()}
    if type(value) is list:
        return [_deep(item) for item in value]
    return value


def _copies(count, template, vary):
    items = []
    for i in range(count):
        item = _deep(template)
        for rule in vary:
            item = _varied(item, rule[0], rule[1], i)
        items.append(item)
    return items


def _varied(item, key, step, i):
    value = item if key == "" else item[key]
    if step == "previous" and i == 0:
        del item[key]
        return item
    if type(step) is str:
        value = value + str(i if step == "suffix" else i - 1)
    else:
        value = value + i * step
    if key == "":
        return value
    item[key] = value
    return item


def _tokens(pointer):
    return [token.replace("~1", "/").replace("~0", "~") for token in pointer[1:].split("/")]


def _node_at(model, tokens):
    node = model
    for token in tokens:
        node = node[token] if type(node) is dict else node[int(token)]
    return node


def _set_at(model, tokens, value):
    if not tokens or (len(tokens) == 1 and tokens[0] == ""):
        return value
    parent = _node_at(model, tokens[:-1])
    last = tokens[-1]
    if type(parent) is dict:
        parent[last] = value
    elif int(last) == len(parent):
        parent.append(value)
    else:
        parent[int(last)] = value
    return model


def pairs(problems):
    """The [problem, pointer] pairs of a validator's result, the form of the `expect` of an invalid case."""
    return [[problem["problem"], problem["pointer"]] for problem in problems]
