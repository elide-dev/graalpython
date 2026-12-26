# Copyright (c) 2026, Elide Technologies, Inc. All rights reserved.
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

"""Opt-in asyncio selector loops for an embedder-controlled GraalPy clock."""

import selectors
import sys
import time

__all__ = ["loop_factory", "install"]


class _GuestSelector(selectors.DefaultSelector):
    def select(self, timeout=None):
        if timeout is None or timeout <= 0:
            return super().select(timeout)

        # The loop already owns the timer queue. Poll ready I/O first, then let the clock
        # advance to the next timer even if external descriptors are still registered.
        ready = super().select(0)
        if ready:
            return ready
        before = time.monotonic_ns()
        time.sleep(timeout)
        if time.monotonic_ns() <= before:
            raise RuntimeError("The GraalPy clock must advance monotonic time during sleep")
        return super().select(0)


def loop_factory():
    """Create a selector loop for asyncio.run(..., loop_factory=loop_factory)."""
    import asyncio
    return asyncio.SelectorEventLoop(_GuestSelector())


_installed = False


def _set_policy(asyncio):
    global _installed

    class GuestPolicy(asyncio.DefaultEventLoopPolicy):
        def new_event_loop(self):
            return loop_factory()

    asyncio.set_event_loop_policy(GuestPolicy())
    _installed = True


class _InstallAfterImport:
    """Delegate the first asyncio import to its normal loader before setting the policy."""

    @classmethod
    def find_spec(cls, fullname, path=None, target=None):
        if fullname != "asyncio":
            return None
        for finder in sys.meta_path[sys.meta_path.index(cls) + 1:]:
            find_spec = getattr(finder, "find_spec", None)
            if find_spec is None:
                continue
            spec = find_spec(fullname, path, target)
            if spec is not None:
                if spec.loader is not None and hasattr(spec.loader, "exec_module"):
                    spec.loader = cls(spec.loader)
                return spec
        return None

    def __init__(self, loader):
        self.loader = loader

    def __getattr__(self, name):
        return getattr(self.loader, name)

    def exec_module(self, module):
        module.__spec__.loader = module.__loader__ = self.loader
        self.loader.exec_module(module)
        _set_policy(module)
        sys.meta_path.remove(type(self))


def install():
    """Use guest timers for future default loops in this interpreter. Call before guest code."""
    if _installed or _InstallAfterImport in sys.meta_path:
        return
    if "asyncio" in sys.modules:
        import asyncio
        _set_policy(asyncio)
    else:
        sys.meta_path.insert(0, _InstallAfterImport)
