# Start-up: one iteration starts the argument's number of fresh processes of the interpreter that
# run `-c pass`, one after the other, and waits for each.
#
# Run with harness.py by .github/elide/codspeed-bench, see benchmarks.txt. The processes get the
# interpreter options of the harness process (those before the harness on its command line).
import subprocess
import sys


def interpreter():
    """The command line of this interpreter up to the script, with its options. GraalPy itself passes on
    only a few options to a process of sys.executable (--experimental-options and some for its backends),
    which the process then gets twice."""
    return [sys.executable] + sys.orig_argv[1:len(sys.orig_argv) - len(sys.argv)]


def __benchmark__(processes=10):
    cmd = interpreter() + ["-c", "pass"]
    for _ in range(processes):
        subprocess.run(cmd, stdin=subprocess.DEVNULL, check=True)
    return processes
