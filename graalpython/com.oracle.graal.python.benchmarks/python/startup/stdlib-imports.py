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
    cmd = interpreter() + [SCRIPT]
    for _ in range(processes):
        run(cmd)
    return processes
