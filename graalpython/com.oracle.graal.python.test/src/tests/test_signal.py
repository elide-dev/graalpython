# Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
# DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
#
# The Universal Permissive License (UPL), Version 1.0
#
# Subject to the condition set forth below, permission is hereby granted to any
# person obtaining a copy of this software, associated documentation and/or
# data (collectively the "Software"), free of charge and under any and all
# copyright rights in the Software, and any and all patent rights owned or
# freely licensable by each licensor hereunder covering either (i) the
# unmodified Software as contributed to or provided by such licensor, or (ii)
# the Larger Works (as defined below), to deal in both
#
# (a) the Software, and
#
# (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
# one is included with the Software each a "Larger Work" to which the Software
# is contributed by such licensors),
#
# without restriction, including without limitation the rights to copy, create
# derivative works of, display, perform, and distribute the Software and make,
# use, sell, offer for sale, import, export, have made, and have sold the
# Software and the Larger Work(s), and to sublicense the foregoing rights on
# either these or other terms.
#
# This license is subject to the following condition:
#
# The above copyright notice and either this complete permission notice or at a
# minimum a reference to the UPL must be included in all copies or substantial
# portions of the Software.
#
# THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
# IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
# FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
# AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
# LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
# OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
# SOFTWARE.
import signal
import subprocess
import sys
import unittest


class SignalTests(unittest.TestCase):
    @unittest.skipUnless(hasattr(signal, 'SIGUSR1'), 'POSIX signals required')
    def test_kill_self_runs_handler_before_return(self):
        import os
        if sys.implementation.name == 'graalpy' and __graalpython__.posix_module_backend() != 'native':
            self.skipTest("requires native signals")
        seen = []
        previous = signal.signal(signal.SIGUSR1, lambda signum, frame: seen.append(signum))
        try:
            for i in range(10):
                os.kill(os.getpid(), signal.SIGUSR1)
                self.assertEqual(seen, [signal.SIGUSR1] * (i + 1))
            signal.signal(signal.SIGUSR1, signal.default_int_handler)
            with self.assertRaises(KeyboardInterrupt):
                os.kill(os.getpid(), signal.SIGUSR1)
        finally:
            signal.signal(signal.SIGUSR1, previous)

    def test_interrupt_main(self):
        import _thread
        for number in (0, -1, signal.NSIG):
            with self.assertRaisesRegex(ValueError, "signal number out of range"):
                _thread.interrupt_main(number)
        seen = []
        previous = signal.signal(signal.SIGINT, lambda n, f: seen.append(n))
        try:
            _thread.interrupt_main()
            self.assertEqual(seen, [signal.SIGINT])
        finally:
            signal.signal(signal.SIGINT, previous)

    @unittest.skipUnless(hasattr(signal, "SIGUSR1"), "requires SIGUSR1")
    def test_interrupt_main_ignored(self):
        import _thread
        # Changing the OS disposition of SIGINT to SIG_IGN also affects child JVMs.
        seen = []
        previous = signal.signal(signal.SIGUSR1, lambda n, f: seen.append(n))
        try:
            for disposition in (signal.SIG_IGN, signal.SIG_DFL):
                signal.signal(signal.SIGUSR1, disposition)
                _thread.interrupt_main(signal.SIGUSR1)
            self.assertEqual(seen, [])
        finally:
            signal.signal(signal.SIGUSR1, previous)

    @unittest.skipUnless(hasattr(signal, "SIGUSR1"), "requires SIGUSR1")
    def test_worker_signal_delivery(self):
        import _thread
        import threading
        import time

        if sys.implementation.name == "graalpy" and __graalpython__.posix_module_backend() == "java":
            self.skipTest("requires native signals")
        delivered = threading.Event()
        seen = []

        def handler(n, f):
            seen.append((n, threading.get_ident()))
            delivered.set()

        previous = signal.signal(signal.SIGUSR1, handler)
        try:
            for send in (_thread.interrupt_main, signal.raise_signal):
                delivered.clear()
                durations = []

                def worker():
                    start = time.monotonic()
                    send(signal.SIGUSR1)
                    durations.append(time.monotonic() - start)

                thread = threading.Thread(target=worker)
                thread.start()
                thread.join(5)
                self.assertFalse(thread.is_alive())
                self.assertLess(durations[0], 1.5)
                self.assertTrue(delivered.wait(5))
            self.assertEqual(seen, [(signal.SIGUSR1, threading.get_ident())] * 2)
        finally:
            signal.signal(signal.SIGUSR1, previous)

    def test_getsignal_rejects_invalid_number(self):
        with self.assertRaisesRegex(ValueError, "signal number out of range"):
            signal.getsignal(0)

    def test_args_validation(self):
        try:
            import _signal
        except ImportError:
            import signal as _signal
        self.assertRaises(OverflowError, lambda : _signal.signal(0x8000000000000000, 0))
        self.assertRaises(OverflowError, lambda : _signal.signal(0x800000000000000, 0))
        self.assertRaises(TypeError, lambda : _signal.signal(_signal.SIGALRM, 0x100))
        self.assertRaises(TypeError, lambda : _signal.signal(_signal.SIGALRM, 'string'))


def test_alarm2():
    import time
    import signal

    class CustomError(RuntimeError):
        pass

    def handler(signum, frame):
        raise CustomError(signum, frame)

    oldhandler = signal.signal(signal.SIGALRM, handler)
    assert oldhandler == signal.SIG_DFL, "oldhandler != SIG_DFL"
    assert signal.getsignal(signal.SIGALRM) is handler, "getsignal handler != handler"

    signal.alarm(1)

    try:
        tries = 20
        while tries:
            time.sleep(0.5)
            tries -= 1
    except CustomError as e:
        assert e.args[0] == signal.SIGALRM
        assert e.args[1].f_code.co_name  # just check that we have access to the frame
    else:
        assert False, "Signal handler didn't trigger or propagate exception"


def test_itimer():
    assert signal.getitimer(signal.ITIMER_REAL) == (0.0, 0.0)
    try:
        old = signal.setitimer(signal.ITIMER_REAL, 1.0, 0.25)
        assert old == (0.0, 0.0), old
        current = signal.getitimer(signal.ITIMER_REAL)
        assert 0.0 <= current[0] <= 1.0, current
        assert current[1] == 0.25, current
        old = signal.setitimer(signal.ITIMER_REAL, 0)
        assert 0.0 <= old[0] <= 1.0, old
        assert old[1] == 0.25, old
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)

    for func, args in (
        (signal.getitimer, (-1,)),
        (signal.setitimer, (-1, 0)),
        (signal.setitimer, (signal.ITIMER_REAL, -1)),
    ):
        try:
            func(*args)
        except signal.ItimerError as e:
            assert e.errno == 22, e
        else:
            raise AssertionError(f"{func.__name__}{args} did not raise ItimerError")


def test_emulated_timers_use_current_handler():
    if sys.implementation.name != 'graalpy' or __graalpython__.posix_module_backend() != 'java':
        return

    import time

    calls = []

    def first(signum, frame):
        calls.append(("first", signum, frame))

    def second(signum, frame):
        calls.append(("second", signum, frame))

    def wait_for_call(timeout=2.5):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if calls:
                return True
            time.sleep(0.01)
        return False

    old_handler = signal.signal(signal.SIGALRM, first)
    try:
        signal.alarm(1)
        signal.signal(signal.SIGALRM, second)
        assert wait_for_call(), "alarm did not trigger handler"
        assert calls[0][0] == "second", calls
        assert calls[0][1] == signal.SIGALRM, calls
        assert calls[0][2].f_code.co_name

        calls.clear()
        signal.signal(signal.SIGALRM, first)
        signal.setitimer(signal.ITIMER_REAL, 0.05)
        signal.signal(signal.SIGALRM, second)
        assert wait_for_call(), "setitimer did not trigger handler"
        assert calls[0][0] == "second", calls
        assert calls[0][1] == signal.SIGALRM, calls
        assert calls[0][2].f_code.co_name

        calls.clear()
        signal.signal(signal.SIGALRM, signal.SIG_IGN)
        signal.setitimer(signal.ITIMER_REAL, 0.05)
        time.sleep(0.2)
        assert calls == []
    finally:
        signal.alarm(0)
        signal.setitimer(signal.ITIMER_REAL, 0)
        signal.signal(signal.SIGALRM, old_handler)


def test_interrupt_loop_traceback():
    if sys.implementation.name == "graalpy" and __graalpython__.posix_module_backend() == "java":
        return
    code = """import signal
def spin():
    while True: pass
signal.signal(signal.SIGINT, signal.default_int_handler)
print("ready", flush=True)
try:
    spin()
except KeyboardInterrupt as exc:
    tb = exc.__traceback__
    while tb.tb_next:
        tb = tb.tb_next
    print(tb.tb_frame.f_code.co_name, tb.tb_lineno)
"""
    with subprocess.Popen([sys.executable, "-c", code], stdout=subprocess.PIPE, stderr=subprocess.PIPE) as proc:
        try:
            assert proc.stdout.readline().strip() == b"ready"
            import time
            time.sleep(0.2)
            proc.send_signal(signal.SIGINT)
            out, err = proc.communicate(timeout=15)
            assert proc.returncode == 0, err
            assert out.strip() == b"spin 3", (out, err)
        finally:
            if proc.poll() is None:
                proc.kill()


def test_interrupt():
    if sys.implementation.name == 'graalpy' and __graalpython__.posix_module_backend() == 'java':
        # Sending SIGINT does not work when using the Java backend for posix
        return
    proc = subprocess.Popen(
        [sys.executable, '-c', 'import time; print("s", flush=True); time.sleep(60)'],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    actual_out = proc.stdout.read(2)
    assert actual_out == b's\n', f"{actual_out=}, {proc.stderr.read()=}"

    proc.send_signal(signal.SIGINT)
    _, stderr = proc.communicate()
    # TODO we should properly make the process exit indicate the signal, but it might not be feasible under JVM/SVM
    # See CPython's main.c:exit_sigint for how they do it
    assert proc.wait() != 0
    assert b'KeyboardInterrupt' in stderr, f"Unexpected stderr: {stderr}"
    assert b'Traceback' in stderr, f"Unexpected stderr: {stderr}"


@unittest.skipUnless(sys.platform.startswith("linux"), "needs POSIX signals and select.poll")
class WakeupFdTests(unittest.TestCase):
    """signal.set_wakeup_fd must wake a native poll() that would otherwise never return.

    asyncio relies on this for SIGCHLD: with no pipes to a subprocess, the only
    thing that can wake the event loop is the byte the signal handler writes to
    the wakeup fd. Without it, the Python-level handler only runs when the main
    thread leaves poll(), which only happens if the kernel delivers the signal
    to that very thread.
    """

    def setUp(self):
        import os
        self.r, self.w = os.pipe()
        os.set_blocking(self.w, False)
        self.old_fd = signal.set_wakeup_fd(self.w)
        self.old_handler = signal.signal(signal.SIGALRM, lambda *args: None)

    def tearDown(self):
        import os
        signal.signal(signal.SIGALRM, self.old_handler)
        signal.set_wakeup_fd(self.old_fd)
        os.close(self.r)
        os.close(self.w)

    def test_set_wakeup_fd_result_and_validation(self):
        import os
        self.assertEqual(signal.set_wakeup_fd(self.w), self.w)
        with self.assertRaisesRegex(ValueError, "invalid fd"):
            signal.set_wakeup_fd(10 ** 6)
        r, w = os.pipe()
        try:
            with self.assertRaisesRegex(ValueError, "non-blocking"):
                signal.set_wakeup_fd(w)
        finally:
            os.close(r)
            os.close(w)
        self.assertEqual(signal.set_wakeup_fd(self.w), self.w)

    def test_wakeup_byte_wakes_blocking_poll(self):
        import os
        import select
        poller = select.poll()
        poller.register(self.r, select.POLLIN)
        # Delivered asynchronously while the main thread is blocked in poll()
        # with no timeout; the poll returns only if the wakeup byte is written.
        signal.setitimer(signal.ITIMER_REAL, 0.2)
        try:
            events = poller.poll()
        finally:
            signal.setitimer(signal.ITIMER_REAL, 0)
        self.assertEqual([(self.r, select.POLLIN)], events)
        self.assertEqual(bytes([signal.SIGALRM]), os.read(self.r, 1))

    def test_handler_runs_after_wakeup(self):
        import select
        import time
        seen = []
        signal.signal(signal.SIGALRM, lambda signum, frame: seen.append(signum))
        poller = select.poll()
        poller.register(self.r, select.POLLIN)
        signal.setitimer(signal.ITIMER_REAL, 0.2)
        try:
            poller.poll()
            # the handler runs once the main thread reaches a safepoint
            for _ in range(100):
                if seen:
                    break
                time.sleep(0.01)
        finally:
            signal.setitimer(signal.ITIMER_REAL, 0)
        self.assertEqual([signal.SIGALRM], seen)
