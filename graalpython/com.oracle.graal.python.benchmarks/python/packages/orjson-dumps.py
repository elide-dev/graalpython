# orjson: the serialising half of orjson-roundtrip.py, on the same document: dumps of the nested
# document tree, also with OPT_INDENT_2 | OPT_SORT_KEYS, and dumps of a list of dataclasses.
#
# Run with harness.py by .github/elide/codspeed-bench, see .github/elide/README.md. The argument is
# the number of users in the document. One iteration does the work ROUNDS times.
import dataclasses
import importlib.util
import math
import os

import orjson

# number of users -> result of one round; the dumps parts of the result of orjson-roundtrip.py
EXPECTED = {
    2500: (4290716, 1962336, 316515),
}
ROUNDS = 4
REL_TOL = 1e-9

# The document of orjson-roundtrip.py, built by its own function.
_spec = importlib.util.spec_from_file_location(
    "orjson_roundtrip", os.path.join(os.path.dirname(os.path.abspath(__file__)), "orjson-roundtrip.py"))
_roundtrip = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_roundtrip)
make_doc = _roundtrip.make_doc


@dataclasses.dataclass
class Event:
    t: int
    kind: str
    value: int


DOC = None
EVENTS = None
_first = []


def _check(size, result):
    """Fails the benchmark on a wrong result. Floats differ in the last digits between platforms."""
    expected = EXPECTED.get(size)
    if expected is None:
        if not _first:
            _first.append(result)
            print("### no expected result for size %d, the first iteration gave %r" % (size, result))
        expected = _first[0]
    if len(result) != len(expected) or not all(
            math.isclose(r, e, rel_tol=REL_TOL) if isinstance(e, float) else r == e
            for r, e in zip(result, expected)):
        raise AssertionError("wrong result for size %d: %r, expected %r" % (size, result, expected))


def __setup__(size=2500):
    global DOC, EVENTS
    DOC = make_doc(size, 11)
    EVENTS = [Event(e["t"], e["kind"], e["value"]) for u in DOC["users"] for e in u["events"]]


def one_round(size):
    dumped = 0
    for _ in range(4):
        dumped += len(orjson.dumps(DOC))
    pretty = len(orjson.dumps(DOC, option=orjson.OPT_INDENT_2 | orjson.OPT_SORT_KEYS))
    events = len(orjson.dumps(EVENTS))
    result = (dumped, pretty, events)
    _check(size, result)
    return result


def measure(size):
    for _ in range(ROUNDS):
        result = one_round(size)
    return result


def __benchmark__(size=2500):
    return measure(size)
