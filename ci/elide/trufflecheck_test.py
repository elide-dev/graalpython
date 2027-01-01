"""Offline checks for the TruffleCheck baseline and artifact verification."""

import contextlib
import hashlib
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import trufflecheck as tc


class TruffleCheckTest(unittest.TestCase):
    def scan(self, line=17, name="Node.java", rule="TruffleGuestLoop", source="while (true) {"):
        return list(tc.findings(f"{tc.SRC}/{name}:{line}: warning: [{rule}] detail\n    {source}\n    ^\n"))

    def test_line_shift_and_other_javac_warnings(self):
        self.assertEqual(list(tc.findings("Node.java:12: warning: Unsafe is internal\n")), [])
        with contextlib.redirect_stdout(io.StringIO()):
            tc.check(self.scan(line=42), [self.scan()[0][0]])
            tc.check(self.scan(line=19, rule="NullAway", source="return x.trim();"),
                     [self.scan(rule="NullAway", source="return x.trim();")[0][0]])

    def test_new_changed_repeated_and_removed_findings(self):
        initial = self.scan()
        baseline = [initial[0][0]]
        for current in (self.scan(name="Other.java"), self.scan(rule="TruffleDeoptLoop"),
                        self.scan(source="while (more) {"), initial * 2, []):
            with self.subTest(current=current), contextlib.redirect_stdout(io.StringIO()):
                with self.assertRaises(SystemExit):
                    tc.check(current, baseline)

    def test_malformed_diagnostic(self):
        for bad in ("unexpected: warning: [TruffleGuestLoop] error", "unexpected: warning: [NullAway] error"):
            with self.subTest(bad=bad), self.assertRaises(SystemExit):
                list(tc.findings(bad))

    def test_bad_cached_artifact(self):
        with tempfile.TemporaryDirectory() as cache, patch.dict(os.environ, TRUFFLECHECK_CACHE=cache):
            (Path(cache) / "tool.jar").write_bytes(b"wrong")
            with self.assertRaisesRegex(SystemExit, "SHA-256 mismatch"):
                tc.artifact("https://example.invalid/tool.jar", hashlib.sha256(b"expected").hexdigest())


if __name__ == "__main__":
    unittest.main()
