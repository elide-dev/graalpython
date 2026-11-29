# Start-up and imports: one iteration starts the argument's number of fresh processes of the
# interpreter that import a fixed set of standard library modules (json, re, decimal, datetime,
# collections, pathlib, argparse, logging, subprocess, typing, dataclasses, asyncio), one after the
# other, and waits for each. The processes run memory/stdlib-imports.py, the script of the
# benchmark memory/stdlib-imports, so both import the same set.
#
# Run with harness.py by .github/elide/codspeed-bench, see benchmarks.txt. The processes get the
# interpreter options of the harness process (those before the harness on its command line).
import os
import subprocess
import sys

SCRIPT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "memory", "stdlib-imports.py")


def interpreter():
    """The command line of this interpreter up to the script, with its options. GraalPy itself passes on
    only a few options to a process of sys.executable (--experimental-options and some for its backends),
    which the process then gets twice."""
    return [sys.executable] + sys.orig_argv[1:len(sys.orig_argv) - len(sys.argv)]


def __benchmark__(processes=3):
    cmd = interpreter() + [SCRIPT]
    for _ in range(processes):
        subprocess.run(cmd, stdin=subprocess.DEVNULL, check=True)
    return processes
