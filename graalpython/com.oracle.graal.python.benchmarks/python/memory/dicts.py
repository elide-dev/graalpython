# Holds the argument's number of small dicts, two string keys each, in a list. Run as a script by
# .github/elide/codspeed-bench, see benchmarks.txt.
import sys

n = int(sys.argv[1])
dicts = [{"name": "foo", "value": i} for i in range(n)]
assert len(dicts) == n and dicts[-1]["value"] == n - 1
