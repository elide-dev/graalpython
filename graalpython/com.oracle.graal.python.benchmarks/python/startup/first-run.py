# First run: one iteration starts the argument's number of fresh processes of the interpreter, one
# after the other, each of which runs a small pure Python workload once (objects and method calls,
# string formatting and splitting, dicts, sorting, generators, closures, exceptions) and checks its
# result; the time is start-up plus the first, cold execution of the code, with no warm-up.
#
# Run with harness.py by .github/elide/codspeed-bench, see benchmarks.txt. The processes run this
# file as a script, with the interpreter options of the harness process (those before the harness
# on its command line).
import os
import subprocess
import sys

EXPECTED = (750.0, ("w0", 20), 1000, 21171191, 2000)


def workload():
    class Vec:
        def __init__(self, x, y):
            self.x = x
            self.y = y

        def add(self, other):
            return Vec(self.x + other.x, self.y + other.y)

        def scale(self, factor):
            return Vec(self.x * factor, self.y * factor)

    points = [Vec(i, -i) for i in range(200)]
    velocity = Vec(0.5, 0.25)
    for _ in range(50):
        points = [p.add(velocity.scale(0.1)) for p in points]
    position = round(sum(p.x + p.y for p in points), 6)

    text = " ".join("w%d" % (i * 7919 % 1000) for i in range(20000))
    counts = {}
    for word in text.split():
        counts[word] = counts.get(word, 0) + 1
    top = sorted(counts.items(), key=lambda item: (-item[1], item[0]))

    def primes(limit):
        composite = set()
        for i in range(2, limit):
            if i not in composite:
                yield i
                composite.update(range(i * i, limit, i))

    def counter():
        count = 0

        def increment():
            nonlocal count
            count += 1
            return count
        return increment

    missing = counter()
    table = {}
    for i in range(2000):
        try:
            table[i]
        except KeyError:
            missing()
    return position, top[0], len(counts), sum(primes(20000)), missing() - 1


def interpreter():
    """The command line of this interpreter up to the script, with its options. GraalPy itself passes on
    only a few options to a process of sys.executable (--experimental-options and some for its backends),
    which the process then gets twice."""
    return [sys.executable] + sys.orig_argv[1:len(sys.orig_argv) - len(sys.argv)]


def run(cmd):
    """Runs cmd and waits for its exit. Not subprocess.run: GraalPy's waitpid polls every 20 ms, which
    rounds every process up to the next 20 ms and makes the row jump by 20 ms per process when a change
    of a millisecond crosses a step. The process holds the write end of a pipe until it exits, so a
    blocking read returns at its exit; waitpid with WNOHANG then reaps it without sleeping. Other
    interpreters wait with subprocess.run, as before."""
    if sys.implementation.name != "graalpy":
        subprocess.run(cmd, stdin=subprocess.DEVNULL, check=True)
        return
    r, w = os.pipe()
    try:
        proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, pass_fds=(w,))
    except BaseException:
        os.close(r)
        raise
    finally:
        os.close(w)
    pid = 0
    try:
        while os.read(r, 4096):
            pass
        while not pid:
            pid, status = os.waitpid(proc.pid, os.WNOHANG)
    finally:
        os.close(r)
        if not pid:
            # Interrupted before the process was reaped: it must not outlive the benchmark.
            proc.kill()
            proc.wait()
    proc.returncode = os.waitstatus_to_exitcode(status)
    if proc.returncode:
        raise subprocess.CalledProcessError(proc.returncode, cmd)


def __benchmark__(processes=3):
    cmd = interpreter() + [__file__]
    for _ in range(processes):
        run(cmd)
    return processes


if __name__ == "__main__":
    result = workload()
    if result != EXPECTED:
        sys.exit("wrong result %r, expected %r" % (result, EXPECTED))
