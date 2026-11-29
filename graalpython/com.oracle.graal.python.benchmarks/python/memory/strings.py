# Holds the argument's number of distinct short strings (up to seven ASCII characters) in a list.
# Run as a script by .github/elide/codspeed-bench, see benchmarks.txt.
import sys

n = int(sys.argv[1])
strings = ["s%d" % i for i in range(n)]
assert len(strings) == n and strings[-1] == "s%d" % (n - 1)
