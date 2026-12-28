"""Check the Bazel launcher's defaults without network access or a BuildBuddy account."""

import os
from pathlib import Path
import runpy
import shlex
import tempfile
import unittest
from unittest.mock import patch


launcher = runpy.run_path(str(Path(__file__).parent / "bin/bazel"))


class BazelLauncherTest(unittest.TestCase):
    def test_graal_matches_mx_imports(self):
        suite = launcher["SUITE"]
        metadata = launcher["PEER"] / f"mx.{suite}/suite.py"
        imports = runpy.run_path(str(metadata))["suite"]["imports"]["suites"]
        pins = {item["version"] for item in imports if "version" in item}
        self.assertEqual(pins, {launcher["GRAAL"]})

    def test_live_checkout_and_graal_override(self):
        workspace = launcher["workspace"]
        with tempfile.TemporaryDirectory() as directory:
            cache = Path(directory)
            work = cache / ("rules_mx-" + launcher["RULES_MX"])
            work.mkdir()
            graal = cache / "local-graal"
            graal.mkdir()
            for _ in range(2):
                self.assertEqual(workspace(cache, graal), work)
                self.assertTrue((cache / "graal").samefile(graal))
                self.assertTrue((cache / "graalpython").samefile(launcher["ROOT"]))

    def test_automatic_profile(self):
        for system, arch, profile in (
            ("Linux", "x86_64", "remote"),
            ("Linux", "aarch64", "graal-cache"),
            ("Darwin", "arm64", "graal-cache"),
        ):
            with self.subTest(system=system, arch=arch), patch.dict(os.environ, GRAAL_BAZEL_REMOTE="auto"), \
                    patch("platform.system", return_value=system), patch("platform.machine", return_value=arch):
                self.assertEqual(launcher["remote_profile"]("test-key"), profile)
                self.assertIsNone(launcher["remote_profile"](""))

    def test_explicit_profile(self):
        for mode in ("cache", "rbe"):
            with patch.dict(os.environ, GRAAL_BAZEL_REMOTE=mode):
                for invalid in ("", "invalid\noption"):
                    with self.assertRaises(SystemExit):
                        launcher["remote_profile"](invalid)
        with patch.dict(os.environ, GRAAL_BAZEL_REMOTE="off"):
            self.assertIsNone(launcher["remote_profile"]("test-key"))

    def test_only_organization_credentials_are_used(self):
        key = launcher["project_key"]
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, clear=True):
            rc = Path(directory) / "user.bazelrc"
            with patch.dict(key.__globals__, ROOT=rc.parent), patch("subprocess.run") as config:
                config.return_value.stdout = ""
                os.environ["GRAAL_BUILDBUDDY_API_KEY"] = "other-organization"
                self.assertEqual(key(), "")
                for prefix in ("", "x-buildbuddy-api-key="):
                    rc.write_text(f"common --remote_header={prefix}project-key\n")
                    self.assertEqual(key(), "project-key")
                os.environ["CI"] = "true"
                self.assertEqual(key(), "")

    def test_metadata_uses_the_source_checkout(self):
        env = dict(GITHUB_SHA="workflow", GITHUB_REF_TYPE="branch", GITHUB_REF_NAME="elide-25.7.x",
                   GITHUB_WORKFLOW="Elide API references", GRAAL_VERSION="25.7.0-elide.5")
        with patch.dict(os.environ, env, clear=True), patch("subprocess.run") as git, \
                patch("subprocess.check_output", side_effect=["release", ""]):
            git.return_value.returncode = 0
            options = [shlex.split(line)[1] for line in launcher["build_metadata"](Path("graal"))]
            self.assertIn("--build_metadata=COMMIT_SHA=release", options)
            self.assertIn("--build_metadata=TAG_WORKFLOW=Elide API references", options)
            self.assertIn("--build_metadata=TAG_VERSION=25.7.0-elide.5", options)
            self.assertFalse(any("BRANCH_NAME=" in flag for flag in options))

    def test_ci_metadata_on_detached_heads(self):
        env = dict(GITHUB_SHA="sha", GITHUB_ACTOR="builder", GITHUB_REPOSITORY="elide-dev/project", GITHUB_RUN_ID="123")
        for refs, expected in (
            (dict(GITHUB_HEAD_REF="feature/one", GITHUB_REF_NAME="1/merge"), "feature/one"),
            (dict(GITHUB_REF_TYPE="branch", GITHUB_REF_NAME="elide-25.7.x"), "elide-25.7.x"),
            (dict(GITHUB_REF_TYPE="tag", GITHUB_REF_NAME="release"), None),
        ):
            with self.subTest(refs=refs), patch.dict(os.environ, {**env, **refs}, clear=True), \
                    patch("subprocess.run") as git, patch("subprocess.check_output", side_effect=["sha", ""]):
                git.return_value.returncode = 0
                metadata = dict(shlex.split(line)[1].split("=", 1)[1].split("=", 1)
                                for line in launcher["build_metadata"](Path("checkout")))
                self.assertEqual(metadata.get("BRANCH_NAME"), expected)
                self.assertEqual(metadata["USER"], "builder")
                self.assertEqual(metadata["GIT_TREE_STATUS"], "Clean")
                self.assertEqual(metadata["BUILDBUDDY_LINKS"], "[GraalVM Dashboard](https://graalvm.elide.dev),"
                                 "[GitHub Actions](https://github.com/elide-dev/project/actions/runs/123)")

    def test_outer_invocation_logs(self):
        outer = (launcher["ROOT"] / "ci/elide/target.bazelrc").read_text().splitlines()
        self.assertIn("build --build_event_binary_file=build_events.binpb", outer)
        self.assertIn("test --build_event_binary_file=test_events.binpb", outer)
        self.assertIn("info --build_event_binary_file=", outer)
        self.assertIn("build --execution_log_compact_file=execution_log.binpb.zst", outer)
        self.assertFalse(any("--execution_log_binary_file=" in line for line in outer))

    def test_auth_is_private_and_removed_after_failure(self):
        main = launcher["main"]
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory)
            rc = work / "user.bazelrc"
            env = dict(BAZEL_REAL="/bin/bazel", BAZEL_OUTPUT_USER_ROOT=directory,
                       GRAAL_BAZEL_REMOTE="rbe", BUILDBUDDY_API_KEY="test-key",
                       GRAAL_BUILDBUDDY_API_KEY="former-tenant", CI="true")

            def run(args, cwd):
                self.assertEqual(cwd, work)
                self.assertNotIn("BUILDBUDDY_API_KEY", os.environ)
                self.assertNotIn("GRAAL_BUILDBUDDY_API_KEY", os.environ)
                self.assertEqual(os.environ["USE_BAZEL_VERSION"], env["BAZEL_REAL"])
                self.assertNotIn("test-key", str(args))
                options = rc.read_text()
                self.assertNotIn("test-key", options)
                self.assertIn("build --config=remote", options)
                self.assertIn("build --config=ci", options)
                settings, self.auth = [Path(shlex.split(line)[1]) for line in options.splitlines()
                                       if line.startswith("import ")]
                defaults = settings.read_text()
                self.assertIn("build --build_metadata=REPO_URL=https://github.com/elide-dev/graalpython", defaults.splitlines())
                self.assertIn("build --build_metadata=VISIBILITY=PUBLIC", defaults.splitlines())
                for line in (
                    "startup --experimental_remote_repo_contents_cache",
                    "build:remote --nobuild_runfile_links",
                    "build:download --build_runfile_links",
                    "build:graal-cache --bes_results_url=https://app.buildbuddy.io/invocation/",
                    "build:graal-cache --bes_backend=grpcs://remote.buildbuddy.io",
                    "build:graal-cache --remote_cache=grpcs://remote.buildbuddy.io",
                    "build:graal-cache --experimental_remote_downloader=grpcs://remote.buildbuddy.io",
                    "build:remote --remote_executor=grpcs://rbe.elide.dev",
                    "build:remote --remote_exec_header=x-buildbuddy-platform.use-self-hosted-executors=true",
                    "build:remote --remote_exec_header=x-buildbuddy-platform.Pool=bb-native-standard",
                    "build:remote --jobs=100",
                    "build:bb-direct --remote_executor=grpcs://remote.buildbuddy.io",
                ):
                    self.assertIn(line, defaults.splitlines())
                self.assertNotIn("graalvm.buildbuddy.io", defaults)
                self.assertEqual(self.auth.stat().st_mode & 0o077, 0)
                self.assertEqual(self.auth.read_text().splitlines(), [
                    "build:graal-cache --remote_header=x-buildbuddy-api-key=test-key",
                    "build:graal-cache --bes_header=x-buildbuddy-api-key=test-key",
                ])
                return 1

            with patch.dict(os.environ, env, clear=True), patch("subprocess.call", run), \
                    patch.dict(main.__globals__, workspace=lambda *_: work, refresh_pins=lambda *_: None):
                self.assertEqual(main(["build", "//graal/graalpy:build"]), 1)
            self.assertFalse(rc.exists())
            self.assertFalse(self.auth.exists())


if __name__ == "__main__":
    unittest.main()
