# TruffleCheck for GraalPy

Run these commands from the GraalPython checkout with its matching Graal sibling and LabsJDK installed.

```sh
mx --java-home=lookup:default python-jvm
python3 ci/elide/trufflecheck.py --report /path/to/findings.txt
```

Omit `--report` for just the rule counts and new findings. Set `TRUFFLECHECK_CACHE` to reuse a local jar cache. The runner verifies both downloaded and cached jars against pinned SHA-256 digests.

The GitHub workflow runs on relevant non-draft pull requests from this repository, pushes to `elide-25.7.x` and manual dispatch. The mx build runs the DSL processor. A second javac pass checks hand-written Java under `graalpython/com.oracle.graal.python/src` against that build's classpath. It stops after flow analysis, with annotation processing disabled. It reads the runtime's native-image initialization policy from the same source tree.

The runner enables the 36 standard JVM rules from [TruffleCheck 0.2.0](https://github.com/elide-dev/trufflecheck/releases/tag/v0.2.0). The two upstream opt-ins, `TruffleCallWithoutLocation` and `TruffleMutableNodeField`, stay off. Every enabled rule, including performance checks, can fail CI.

## Reviewing a change

* Inspect new diagnostics at the reported file and line. Check the callers of uncached helpers, especially whether a call executes once during specialization or per guest operation. Measure hot paths and exercise both cached and uncached cases.
* For guest interop, use Truffle libraries and bind inlined nodes to the DSL target. The public context builders and host session own embedding operations. The process builder requires the polyglot `Redirect` type. Exceptions for those cases are scoped to the specific rule and entry point or type.
* When a warning is a false positive, explain the invariant next to a rule-specific suppression. Keep the scope as small as possible.
* After fixing or reviewing a finding, run `python3 ci/elide/trufflecheck.py --update-baseline`, inspect the diff, and rerun without that flag. This command records **all** current diagnostics. Avoid accepting unrelated increases.

The baseline is a list of outstanding diagnostics. Each entry identifies a rule, relative path and source statement. Duplicate entries preserve multiplicity. Changing line numbers alone has no effect. A new diagnostic or a stale entry fails CI. Identical statements in the same file are indistinguishable, so use the full report to locate each occurrence.

Run `python3 ci/elide/trufflecheck_test.py` for the offline tests.
