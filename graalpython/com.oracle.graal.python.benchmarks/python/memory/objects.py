# Holds the argument's number of instances of a small class with two attributes in a list: the
# workload of heap/allocate-objects.py, without its sleep. Run as a script by
# .github/elide/codspeed-bench, see benchmarks.txt.
import sys


class MyObject:
    def __init__(self, name, value):
        self.name = name
        self.value = value


n = int(sys.argv[1])
objects = [MyObject("foo", i) for i in range(n)]
assert len(objects) == n and objects[-1].value == n - 1
