# Elide's CI for this fork

This repository is a fork of [oracle/graalpython](https://github.com/oracle/graalpython). Everything
the fork adds to CI is in this folder and in workflow files named `elide-*.yml`. GitHub only reads
workflows from `.github/workflows`, so the workflow files cannot live here. The package benchmarks
live with GraalPy's other benchmarks, in a folder of their own (see "Package benchmarks").

The fork does not edit upstream's files, so merging from upstream cannot conflict with its CI. The
one exception is listed at the end.

## Branches

| Branch | What it is |
|---|---|
| `master` | A copy of upstream's `master`. Nothing is merged into it; it only moves forward to upstream's commits. |
| `develop` | The fork's main branch and the repository's default branch. Pull requests are merged here. |
| `elide-*.x` | The fork's release branches, each on top of one upstream release. |

Upstream's changes reach `develop` through a pull request that merges `master` into it. Merge that
pull request with a merge commit, never squashed or rebased: a squash drops the link to upstream's
history, and every later merge would conflict with it.

`git diff master develop` shows what the fork changed.

## Workflows

| Workflow | Runs on | What it does |
|---|---|---|
| `elide-ci.yml` | pull requests that are not drafts, pushes to `develop` and `elide-*.x` | Upstream's tests of the native standalone, on Linux amd64 |

The jobs are upstream's, read from `ci.jsonnet`. The selection is `ci-jobs.txt`. To run another
upstream job, add a line there. `ci-plan` turns the file into the job filter and fails when a line
no longer matches a job.

The fork is about the native build of GraalPy, so only jobs that test the native standalone are
selected: no style checks, no tests on the JVM standalone and no Java unit tests.

Two jobs are written out in `elide-ci.yml` instead of selected, because upstream's versions do not
work on GitHub. The comments in the workflow say why.

- The build of the native standalone that all tests run on.
- GraalPy's own Python tests, including the C API tests, on the native standalone.

## Benchmarks

`elide-codspeed.yml` measures the wall time of GraalPy's C API micro benchmarks, its pure Python
meso benchmarks and benchmarks of real packages on a native standalone and reports it to CodSpeed
(https://app.codspeed.io/elide-dev/graalpython). It runs on pushes to `develop` and `elide-*.x`,
and on pull requests that carry the label `perf:bench`. `codspeed-bench` is the driver that runs
the benchmarks and writes the results.

The suites of `codspeed-bench` that the workflow runs:

| Suite | What it measures | Files |
|---|---|---|
| `micro-native` | C API micro benchmarks, warmed up | upstream's `micro`, table in `mx_graalpython_bench_param.py` |
| `meso` | pure Python benchmarks, warmed up | upstream's `meso`, table in `mx_graalpython_bench_param.py` |
| `packages` | real packages, warmed up (see "Package benchmarks") | the fork's `packages` |
| `interp` | some `meso` benchmarks without the JIT compiler (see "Interpreter, start-up and memory") | the fork's `interp` table, upstream's `meso` files |
| `startup` | fresh processes: start-up, imports, a first run | the fork's `startup` |
| `memory` | peak RSS (and wall time) of fresh processes holding data | the fork's `memory` |

The workflow also writes the peak RSS of every benchmark to the run's summary page
(`walltime-summary.md`).

### What CodSpeed gets

CodSpeed compares the fastest round of each row with the base branch. On rows where a few iterations
happen to run without a garbage collection, the fastest round says little about the others (the
orjson rows once had a fastest iteration of 0.52 s and a median of 2.9 s), and a change that halves
the median could show as a regression. `codspeed-bench` therefore gives CodSpeed one value per timed
row: the median of the second half of its iterations (the first half is warm-up), the same in every
round, with a spread of zero, in the same way as the peak RSS rows (see "Peak RSS on CodSpeed"). With
`--interpreter cpython` (four iterations) that is the median of the last two. Row names are
unchanged. `walltime-summary.json` keeps every iteration's duration (`durations_s`) and the
statistics of the second half (`min_ns`, `median_ns`, `stdev_ns` and so on); the artifact
`codspeed-walltime-<attempt>` of every run has it.

Some rows land on different speeds for identical source, decided by the build or by the individual
process (in GraalVM's compiler queue and image build, which the fork cannot change). They cannot
guard against regressions and only raise false alarms. `INFORMATIONAL` in `codspeed-bench` lists them,
each with the reason; the fork does not edit upstream's table, where most rows are defined, so the
list is in the driver, next to `SKIP`. An informational row is measured as before and kept in
`walltime-summary.json` (under `measured`, and its name and reason under `informational`) and in a
section of its own on the summary page, but is not reported to CodSpeed, so CodSpeed shows no
comparison for it. `--list` marks it. Remove its line from `INFORMATIONAL` to report it again; its
history on CodSpeed continues under the same name. The diagnose job runs informational rows like any
other.

The standalone and the packages' wheels are built on the pool. The measurement runs on the
benchmark runner with the label `linux-amd64-bench`, which is shared between repositories, so only
the measurement runs there.

### Comparing with the base

Two builds of the same commit are not the same program. The image builder's results differ in
details from build to build (two builds of one commit had 172,408 and 172,409 reachable methods, and
one method compiled to a different size), so the methods after that point sit at other addresses:
about three quarters of the compiled code moved, relative to cache lines too. Every pull request
moves the code in the same way. Two processes of the same binary differ as well: some rows land on one
of a few levels per process (c-upcall-builtin-function 0.118 or 0.130 s in processes of one build,
also with synchronous compilation; euler31 by the timing of the compiler thread). Measured in one
job, two processes of one binary differed by as much as two builds (90th percentile over the 82 rows
5.1 % and 8.5 %, largest 19 % in both). A row measured once on a pull request and once on its base
therefore differs by chance by up to its spread between builds of identical source, which for half of
the rows is more than CodSpeed's threshold of about 10 %. Rows that neither touches drift by less than
0.2 % over days, but rows that start processes once ran 4 to 6 % slower for the length of one job on
every side of it.

So a pull request is compared in its own run, with the spread taken into account:

1. `build` builds the merge commit (`head`) and its first parent (`base`), each twice (`head2`,
   `base2`), on whichever machines of the pool pick the jobs up; `wheels` builds the packages for each.
2. `walltime` measures `head` and `base` in one job, one process each per row, the order of the two
   turning from row to row, counted over every benchmark of the suites (`codspeed-bench --side`).
   Both standalones are unpacked the same way into slots of one path length, the head into `s1` and
   set up first (version check, virtual environment), the base into `s2`. The benchmark files and the
   driver are the head's for both. `codspeed-compare` takes each row's change, ln(head / base), and compares it with
   the row's threshold T = max(3 x sqrt(2) x sigma, range, 2 %), where sigma and range are the row's
   spread between builds of identical source from `codspeed-noise.txt`. Rows beyond T, and every row
   of a suite whose geometric mean moved by more than 3 x sigma of the suite (the cutoff of the final
   decision), are candidates. The peak RSS of a row of the suite `memory` is a row of its own
   (`memory/<name>[peak-rss]`), with its own spread.
3. `confirm` measures the candidates again with `head2` and `base2`, crossed against the first pair:
   `base2` is unpacked and set up first and takes the head's slots (`s1`, `v1`, copy 0 of the benchmark
   files, `--slot-order`), `head2` the base's, and every row runs its two sides in the reverse of the
   order it had in the first pair (`--invert-order-of`; the verdict counts the rows for which that
   held). A row is changed only when the
   second pair shows a change beyond T as well, in the same direction: a build that landed on a rare
   level does so independently of the other builds. Both pairs must have measured a row in the same
   way (workload and identity, see below); a row that differs is not confirmed and fails the run. A suite is changed when both pairs moved, in the
   same direction, and their mean is beyond 3 x sigma of the suite. The verdict goes to the run's
   summary page (`verdict.md` in the artifact `codspeed-confirm-<attempt>`): each flagged row's change,
   threshold, sigma and the largest difference seen between builds of one source; each suite's change
   with an approximate noise band (+- 1.96 sigma, sigma taken as known; not a confidence interval: it
   ignores that the second pair is measured only after the first moved, and the uncertainty of
   sigma); and for every row and suite the minimum detectable effect (MDE), the smallest change the
   two stages report with probability 80 % if the noise is normal with the sigma of
   `codspeed-noise.txt`. A change smaller than the MDE can be there unreported: "within spread" is not
   "unchanged". A row that failed on either side is shown as failed, and a suite that misses one of its
   rows as incomplete; a failure fails the run after the other rows were reported. So does a row
   that a summary was to measure and has neither as measured nor as failed, a summary without the
   side `base`, and a candidate that the second pair did not measure (`codspeed-failures`). With
   `--defer-failures` the driver writes its summary and exits 0 also when every row failed, so that
   the comparison and the report still run.
4. A pull request shows on CodSpeed only the rows the comparison confirmed as changed
   (`report-rows.txt`), from the measurement of `walltime`, also rows that are `INFORMATIONAL` in
   `codspeed-bench` (those have no history on CodSpeed: they appear as new). When nothing changed,
   the report is skipped and the run succeeds; a listed row that the measurement does not have is an
   error. CodSpeed compares what it gets with its own baseline, the base branch's stored measurement
   of other builds: a row within its spread here could cross CodSpeed's threshold there by chance (an
   unconfirmed candidate with T 7.8 % and d1 +9.6 % failed CodSpeed's check once), so none is sent,
   and CodSpeed shows the base branch's value for every other row. CodSpeed's check therefore cannot
   flag a row the comparison did not confirm. For a confirmed row its number is against another build
   than this run's base, so the size it shows can differ from the change on the summary page, which is
   the authoritative one. The history of every row on CodSpeed comes from the pushes to `develop` and
   `elide-*.x`, which measure one build and report every row that is not `INFORMATIONAL`.
5. The job `comment` posts the verdict, shortened (`comment.md`: the summary line, the rows that are
   not within their spread, the suites and a link to the run), as one comment on the pull request,
   which later runs of the pull request edit in place. It runs on the pool, and is the only job with
   `pull-requests: write`; pull requests from forks are not measured, so the default token can write.
   It is best effort: when the comment cannot be written it warns and the run still passes, and a run
   whose head is no longer the pull request's (a re-run of an older run) leaves the comment alone.

Both measuring jobs of a comparison run their measurement inside the CodSpeed runner, as a push
does, with nothing uploaded (`CODSPEED_SKIP_UPLOAD`): the runner sets variables such as
`PYTHONHASHSEED=0` and runs the command in its own systemd scope (`codspeed.slice`) on this host, so a
pull request's rows are measured in the same environment as the history they are compared with on
CodSpeed. `codspeed-bench` records the environment of its processes (CPU affinity, control group,
`PYTHONHASHSEED`) in `walltime-summary.json`. Every side runs the benchmark files from its own copy
(`mxbuild/codspeed-sides/<n>`, the head at 0 also in a push): the C API benchmarks compile their
extension into a cache next to the files, keyed by the C source only, and the interpreter writes the
files' bytecode next to them, keyed by GraalPy's bytecode version only; shared, one side would load
the extension compiled against the other side's headers. The summary records the hash of every
extension each side compiled (`extensions`; of each module name the last compile: several C API
benchmarks compile modules of the same name). Each side also has its own standalone, virtual
environment and wheels, built with its own interpreter. The copies are one per checkout: a second run
of the driver in the same checkout waits until the first has finished (a lock next to them).

The first push to `develop` with the comparison (pull request 43) changes how some rows are measured
under their existing names, so their history on CodSpeed is expected to step once there: the three
`startup` rows time the new wait for their processes (without GraalPy's 20 ms `waitpid` rounding;
pull request runs already showed a large step for `startup/pass` and a smaller one for
`startup/first-run` against the older history); every row now runs from the copy of the benchmark
files (other working directory and paths in `argv`, fresh bytecode caches), and the five `memory`
rows' wall time includes starting the process in its own session. Steps of these rows at that push
are the change of the measurement, not of the interpreter. Not every push is measured either: only one
run per branch waits for the host, so a push that arrives while another one's run waits replaces it.

What the comparison can see, with the spreads of `codspeed-noise.txt` (80 %, normal noise): the
geometric mean of a suite moving by 3.5 % (startup, meso), 5.1 % (micro-native), 6.5 %
(interp), 7.2 % (packages) or 8.9 % (memory); single rows from 2.1 % (the quietest, c-magic-bool and c-upcall)
to more than 100 % (euler31); 59 of the 82 timed rows only from more than 10 %. The arithmetic of what more measurements would buy is in "Sensitivity" below.

Without candidates `confirm` only decides (and reports nothing, nothing having changed). The build
and wheel artifacts are kept for one day: re-running `confirm` alone with candidates works only within
that day. A pull request run occupies the benchmark host for about
twice as long as a push run: the head and the base, about 28 minutes each, plus the candidates
(typically a few rows, a whole suite when its mean moved).

A manual run with the input `base` (a branch or commit) compares the same way and reports nothing to
CodSpeed; with `same-binary` it also measures the head's first build a second time, as a third side,
which shows the spread between processes of one binary:

```sh
gh workflow run elide-codspeed.yml --ref <branch> -f base=develop -f same-binary=true
```

`codspeed-noise.txt` is written by `codspeed-noise` from `walltime-summary.json` files of builds of
identical source, grouped by source. Give each comparison run of a commit against itself a `--group`
of its own: its sides were measured in one job, as a pull request's are, so the state of the host
during that job cancels, as it does in a pull request's comparison (the start-up rows once ran 6 %
slower for the length of one job). The start-up rows rest on eight such runs so far. Refit it when the
spread changes (for example after a change of GraalVM), with the summaries of such runs; the side
`again` of a `same-binary` run is the head's build once more and is left out. Each row's line keeps the
workload arguments it was fitted with and its identity: a hash of the row's own file and of how it is
run (the interpreter options of its suite, its harness options and iteration count; `codspeed-bench
--list` shows it). Each suite's line keeps the rows its geometric mean was fitted on. A row without a
line, or whose arguments or identity changed since, is uncalibrated: it gets T = 15 %. A suite's
geometric mean is taken over its fitted rows only (a new row is judged on its own); a suite that
lost one of them, or one of whose rows is uncalibrated, is uncalibrated and not judged, since its
spread was fitted on other workloads. The files that the rows of whole suites share are checked by
suite (`SHARED_INPUTS` of `codspeed-bench`, their hashes in the `shared:` lines of the file and under
`shared_inputs` in `walltime-summary.json`): `harness.py` for every suite but `memory`, the C extension
helper (`tests/__init__.py`) for the C API suites, the package pins (`packages/requirements.txt`) for
`packages`. When one changed since the fit, the rows of those suites are uncalibrated and the suites
not judged; when the two pairs ran with different ones, those rows are not confirmed (measured
differently) and the run fails. The job `config` warns about all of these. Not checked: the data files
and modules a benchmark reads, the GraalVM and compiler versions, and the host: a change of those
needs a refit by hand. `codspeed-noise --stamp` writes the identities and shared hashes of the current
files into the file without refitting, for a change that does not touch what is timed. `host-state` prints the processor, its
frequency policy, transparent huge pages, address space randomization, other load and the time the
hypervisor took (steal) before every measurement, and every process records its steal and the load
average in `walltime-summary.json` (`steal_s`, `load1`).

#### Sensitivity

The MDE of a suite follows from its sigma: with the two stages it is about 4.5 sigma (80 %;
`codspeed-compare` computes it). Measuring a suite on more pairs of builds divides its
noise by the square root of their number; a pair of builds costs the same host time as one more
process of each side, and removes the build-to-build part of the noise as well as the process part,
so more builds are never worse than more processes for the same host time. With m pairs and no screen
the MDE is (3 + 0.84) x sigma x sqrt(2 / m). Host minutes per pair (both sides) from a comparison run:

| suite | sigma | MDE now | MDE, always two pairs | pairs for 3 % | host min per pair | host min for 3 % |
|---|---:|---:|---:|---:|---:|---:|
| interp | 1.45 % | 6.5 % | 5.7 % | 8 | 0.2 | 2 |
| memory | 1.96 % | 8.9 % | 7.8 % | 13 | 0.3 | 4 |
| meso | 0.78 % | 3.5 % | 3.0 % | 3 | 26.7 | 80 |
| micro-native | 1.15 % | 5.1 % | 4.5 % | 5 | 9.8 | 49 |
| packages | 1.59 % | 7.2 % | 6.3 % | 9 | 13.6 | 122 |
| startup | 0.80 % | 3.5 % | 3.1 % | 3 | 0.4 | 1 |

Giving the extra pairs only to the rows that dominate a suite's noise saves little: assuming its rows
independent, packages would need 36 instead of 39 host minutes, but its rows are not independent (its
fitted sigma, 1.59 %, is larger than the 0.92 % its rows' sigmas give), so its noise is common to the
rows of a build and only more builds of the whole suite remove it. So 3 % for packages (about two
hours of the host per pull request) is out of reach within an hour; meso reaches about 3 % when it is
always measured on both pairs (27 more minutes); interp needs eight pairs of builds, two minutes of the
host but six more builds of each side on the pool. Not built.

### Package benchmarks

The suite `packages` of `codspeed-bench` measures pydantic, orjson, pandas, numpy and lxml. Its
files are next to upstream's benchmarks, in the fork's own folder
`graalpython/com.oracle.graal.python.benchmarks/python/packages`, which upstream does not have, so
merges from upstream cannot conflict with it:

| Benchmark | What one iteration does |
|---|---|
| `pydantic-json` | `validate_json` and `dump_json` of a list of nested models with a discriminated union, and `model_dump_json`/`model_validate_json` per model |
| `pydantic-models` | `model_validate` from dicts and `model_dump`, `model_validate_json` and `model_dump_json`, of nested models with a field validator |
| `orjson-roundtrip` | `dumps` and `loads` of a nested document, also indented with sorted keys, and `dumps` of dataclasses |
| `orjson-loads` | the `loads` of `orjson-roundtrip`, on the same document |
| `orjson-dumps` | the `dumps` of `orjson-roundtrip`, on the same document: compact, indented with sorted keys, and dataclasses |
| `pandas-csv` | `read_csv` of an in-memory CSV (dates, a categorical column), a filter, `to_csv`, a groupby |
| `pandas-str` | `Series.str` methods (strip, lower, contains, extract, split, replace, title) and `to_datetime` |
| `pandas-groupby-merge` | merges of a fact table with two dimension tables, groupby aggregations, `pivot_table`, a grouped rank |
| `pandas-apply` | `DataFrame.apply(axis=1)`, `Series.apply` and `Series.map` with Python functions, `iterrows`, `itertuples` |
| `numpy-small-ops` | a particle simulation on many 3-element arrays from a Python loop |
| `numpy-vectorized` | ufuncs, reductions, sort, percentile, an FFT and a small linear solve on large arrays |
| `lxml-xpath` | parse, XPath queries, edits and serialization of an XML document, and `lxml.html` parsing of a table |

Each file is in the format of upstream's `harness.py`, like the files in `meso` and `micro`:
`__setup__(size)` builds the input from a fixed seed and is not measured, `__benchmark__(size)` is
one measured iteration and calls `measure(size)`. Some benchmarks repeat the work `ROUNDS` times
per iteration on smaller data. That was meant to make their iterations on GraalPy steadier, and it
did not: orjson-roundtrip, pandas-csv, pandas-str, pandas-groupby-merge and lxml-xpath still vary
by up to a factor of ten from one iteration to the next. A diagnose run (see "Diagnosing noisy rows")
traced the variation to garbage collection pauses, which take 40 to 70% of an iteration on these
rows, from two causes in GraalPy's memory management:

- On orjson-roundtrip, pandas-csv, pandas-str and lxml-xpath the heap that survives a full
  collection grows with every iteration (by 20 to 110 MB per iteration), although the benchmarks
  keep nothing between iterations; it is only released after the last iteration. Collections
  therefore take longer and longer (up to 7.6 s), and an iteration is slow when one falls into it.
- On pandas-groupby-merge, native allocations reach GraalPy's native memory limit
  (`--python.InitialNativeMemory`, 256 MB) more often in every iteration, and each time GraalPy
  forces full collections, up to 65 in one iteration, until it doubles the limit. Durations follow
  the iteration number (17 s at iteration 10, 16 s at iteration 22, about 1 s after each doubling).

The rows measure GraalPy's default behaviour, so they keep this variation until it is fixed.

Every iteration (or round) compares its result
with `EXPECTED[size]` in the file and fails the benchmark when it differs; floats are compared with a
relative tolerance, because they differ in the last digits between platforms. Unlike upstream's
`macro` benchmarks, the files do not call `ensure_packages`: the packages are installed before the
run, from the wheels built on the pool.

The fork does not edit upstream's benchmark table, `mx.graalpython/mx_graalpython_bench_param.py`,
so the folder has its own, `benchmarks.txt`: the benchmarks with their harness arguments (iterations
and size). The size is part of the name on CodSpeed, for example
`graalpython/com.oracle.graal.python.benchmarks/python/packages/pandas-csv.py::packages/pandas-csv[200000]`.

The files are written for the fork and carry no copyright header. Upstream's style job, which this
CI does not run (see below), would flag them for the missing Oracle header.

To add a benchmark:

1. Write `<name>.py` in the `packages` folder and add a line to its `benchmarks.txt`. Size it so that an
   iteration takes about 0.2 to 3 s on GraalPy, and give it enough iterations that the second half,
   which is what is reported, is warmed up (40 for the current ones).
2. Run it with CPython, for example
   `python graalpython/com.oracle.graal.python.benchmarks/python/harness.py graalpython/com.oracle.graal.python.benchmarks/python/packages/<name>.py -i 4 <size>`
   with the `python` of a virtual environment that has the folder's `requirements.txt` installed. For a size
   without an entry in `EXPECTED`, the first iteration prints its result and the others are compared
   with it; copy it into `EXPECTED`.
3. `python3 .github/elide/codspeed-bench --python <that environment's python> --suite packages --bench <name>`
   runs it as the workflow does.
4. A new package goes into the folder's `requirements.txt` with all its dependencies pinned.
   A package with compiled code also needs a build line in the `wheels` job of `elide-codspeed.yml`.

The versions are pinned in the folder's `requirements.txt`. The compiled packages are built
from source with GraalPy's pip, which applies GraalPy's patch for the version from
`graalpython/lib-graalpython/patches/metadata.toml`; a new version needs a patch there or none at
all. A version change changes the measurement, so make it in a pull request of its own.

The `wheels` job builds the wheels on the pool with the standalone of the run, every run, without a
cache: numpy without an external BLAS or LAPACK (numpy's own slower fallback routines, which is why
the linear algebra in `numpy-vectorized` is small), pandas against that numpy, lxml with libxml2 and
libxslt linked in statically, pydantic-core and orjson with a Rust toolchain installed into the
job's temporary directory. The pure Python packages come from PyPI as wheels. The job fails when a
wheel needs a shared library other than glibc, libstdc++ and libgcc_s, because the benchmark host
has only its base libraries and nothing can be installed there. `check` installs the wheels without
a network (`package-venv`) and runs every package benchmark for four iterations; `walltime` installs them into a
virtual environment in the job's temporary directory and runs the suite with that environment's
interpreter (`--suite-python`).

### Interpreter, start-up and memory

Three more suites of `codspeed-bench`, each with a `benchmarks.txt` in its own folder next to
`packages`; like the package benchmarks, their files carry no copyright header. Their sizes are estimates for the benchmark host; a resize is a change of one line in
`benchmarks.txt` and starts a new history on CodSpeed, because the size is part of the name.

`interp` runs some of upstream's `meso` benchmarks (richards3, bm-float, nbody3, raytrace-simple,
fannkuchredux3, fasta3) with Truffle compilation switched off, `--experimental-options
--engine.Compilation=false`: the speed of code that is not compiled, which is what most code runs at
before the compiler gets to it. Its table names the files in `meso` and gives sizes much smaller than
those of `meso`, for iterations of about 0.2 to 1 s. The options belong to the suite: the driver
gives them to every benchmark of it, also when reporting to CodSpeed, where `--python-arg` is
refused. The rows are `interp/<name>[<size>]`, next to `meso/<name>[<size>]`.

`startup` is in the harness format, but one iteration starts fresh processes of the interpreter
(`sys.executable`, with the interpreter options of the harness process, from `sys.orig_argv`), one
after the other, and waits for each; the workload argument is the number of processes, so that an
iteration takes at least about 0.3 s. On GraalPy the wait is not `subprocess.run` (on CPython it
is, as before): GraalPy's `waitpid` polls every 20 ms, so every process would count as a whole number of 20 ms steps, and a change of a
millisecond that crosses a step would move `stdlib-imports` by 20 ms per process (it did, by 7.7 %,
between builds of the same commit). The process inherits the write end of a pipe; the benchmark
blocks in a read of the pipe until the process exits and then reaps it with `WNOHANG` (an
interrupted wait kills the process; `codspeed-bench` runs every benchmark in its own process group
and kills the whole group on its timeout):

| Benchmark | What each process does |
|---|---|
| `pass` | `-c pass` |
| `stdlib-imports` | imports json, re, decimal, datetime, collections, pathlib, argparse, logging, subprocess, typing, dataclasses and asyncio (`memory/stdlib-imports.py`) |
| `first-run` | a small pure Python workload, once (`startup/first-run.py` as a script), and checks its result |

`memory` is not in the harness format. Its benchmarks are scripts: every iteration runs one in a
fresh process, `<interpreter> <name>.py <size>`, and the driver takes the wall time of the whole
process and its peak RSS (`ru_maxrss` from `wait4`). The scripts mirror upstream's `heap` benchmarks,
which sleep 3 s per process for upstream's memory sampling, without the sleep:

| Benchmark | What the process holds when it exits |
|---|---|
| `idle` | nothing; the interpreter after start-up (`heap/post-startup.py`) |
| `stdlib-imports` | the modules of `startup/stdlib-imports` |
| `objects` | a list of 1,000,000 instances of a class with two attributes (`heap/allocate-objects.py`) |
| `dicts` | a list of 1,000,000 dicts with two string keys |
| `strings` | a list of 1,000,000 distinct strings of up to 7 characters |

The peak RSS includes everything the process allocated on the way, garbage included, and depends on
GraalPy's heap sizing; that is what a user of the interpreter pays for.

#### Peak RSS on CodSpeed

CodSpeed takes only times, so every benchmark of `memory` gives two rows there:

- `memory/<name>[<size>]`, the wall time of one process, from the start of the interpreter to its
  exit, and
- `memory/<name>[<size>][peak-rss: 1 ms = 1 MiB]`, whose "time" is the peak RSS of one process:
  1 ms on CodSpeed is 1 MiB, so 300 ms is 300 MiB. The value is the median over the processes of the
  second half of the iterations (the ones whose durations are the samples of the first row), the
  same in every round, so its spread is zero and "faster" means "smaller".

Both are in the same result file. `walltime-summary.json` keeps the peak RSS rows apart from the
times, under `memory`, each with `"kind": "memory"`, the unit (KiB), the row it belongs to (`of`) and
the peak RSS of every process; `measured` keeps the times as before, with `rss_kb_per_process` and
`peak_rss_kb` added for the benchmarks of `memory`.

`walltime-summary.md`, written next to it and appended to the run's summary page, lists the peak RSS
of every benchmark of every suite. For a harness benchmark it is that of the whole harness process
over all iterations, including the compiler's memory; for `startup` on Linux it is the larger of the
harness process and the processes it started (`wait4` counts the children a process waited for);
for `memory` it is the value of the peak RSS row.

To compare with CPython on the same machine, `--interpreter cpython` leaves out the options of
`interp` (the rows then measure CPython's interpreter on the same sizes), for example
`python3 .github/elide/codspeed-bench --python python3.13 --interpreter cpython --suite interp startup memory --output <dir>`.
See "CPython baseline" for the same on the benchmark host.

### CPython baseline

CodSpeed compares a row only with the same row of the base branch, so the comparison with CPython is
a run of the same workflow on CPython, in a pull request that is never merged: on its report every
row of `develop` (GraalPy) is set against the same row on CPython.

`DEFAULT_INTERPRETER` at the top of `elide-codspeed.yml` is `graalpy`. The never-merged pull request
"CPython baseline for CodSpeed (do not merge)", branch `bench/cpython`, sets it to `cpython` and
carries the label `perf:bench`; it is refreshed by rebasing it onto `develop`. A manual run takes
`-f interpreter=cpython`. The job `config` refuses `cpython` on pushes and on `develop` and
`elide-*.x`, whose history CodSpeed keeps, and with `diagnose`.

With `cpython` the workflow does not build GraalPy or the wheels. Instead the job `cpython` installs
CPython with uv (the version pinned in the workflow, `UV_VERSION`), as the python-build-standalone
build named by `CPYTHON_BUILD`, currently `cpython-3.13.17-linux-x86_64-gnu`: CPython 3.13, the
version GraalPy implements, built with profile-guided optimization and LTO like the CPython of most
users. uv pins the build and checks its hash. `check` and `walltime` fail when its version is not the
one in GraalPy's `patchlevel.h` (after a merge from upstream that moves GraalPy to a new Python
version, `CPYTHON_BUILD` has to follow) or when it lacks `--enable-optimizations` or `--with-lto`,
because a slower CPython would flatter GraalPy. The same job
downloads PyPI's wheels of the versions in `packages/requirements.txt` for that CPython, which
`check` and `walltime` install without a network with `package-venv`, as for GraalPy. PyPI's numpy
links OpenBLAS, while the numpy built for GraalPy uses numpy's own fallback routines, so
`numpy-vectorized` (its linear solve) compares different libraries.

`codspeed-bench --interpreter cpython` runs the same benchmarks with the same names and workload
arguments. It differs from a GraalPy run in three things:

- The interpreter options of a suite (those of `interp`) are not given; `interp` then measures
  CPython's interpreter, which is all CPython has, on the small sizes.
- The benchmarks of `CPYTHON_SKIP` in `codspeed-bench`, which cannot run on CPython, are not run.
  They are listed with the reason under `skipped` in `walltime-summary.json` and on the summary page.
  Any other benchmark that fails fails the job, as on GraalPy.
- `walltime` runs at most four iterations per benchmark (`--max-iterations 4`): CPython has no
  compiler to warm up, and the sizes are chosen for GraalPy's compiled code, on which CPython is many
  times slower. The median of the second half is still what is reported.

Both interpreters are checked: `codspeed-bench` refuses to run when `--interpreter` is not the
`sys.implementation.name` of the interpreters it runs, so CPython's times cannot end up in GraalPy's
history or the other way round. `walltime-summary.json` has `"interpreter"` and `skipped` (also for
the rows of `SKIP` on GraalPy), and `informational` (see "What CodSpeed gets"); the other keys are
unchanged.

### Diagnosing noisy rows

A manual run of `elide-codspeed.yml` with the input `diagnose` set measures without reporting to
CodSpeed. Instead of `walltime`, its job `diagnose` runs the benchmarks selected by the input
`bench` on the benchmark host once per interpreter option set named in `variants`, with the number
of iterations of `iterations`. `bench` is matched against `suite/name` of every suite the walltime
job measures, so it can select any row, informational rows included (`codspeed-diagnose --suite`
narrows the suites):

```sh
gh workflow run elide-codspeed.yml --ref <branch> -f diagnose=true -f variants=gc-log,default
```

The option sets are the lines of `codspeed-diagnose.txt` (`all` runs every line). `codspeed-diagnose`
runs `codspeed-bench` once per set with the set's options (`--python-arg`) and keeps, in the
artifact `codspeed-diagnose-<attempt>`: every iteration's duration and the peak RSS of each
benchmark process (`<set>/walltime-summary.json`), the complete output of each process with the GC
log (`<set>/<benchmark>.log`), the collections per iteration (`diagnose-summary.json`) and the tables
(`diagnose.md`, also on the run's summary page). `check` starts the interpreter once with every set
first, so that an option the build does not know fails on the pool, and fails when `bench` selects
no benchmark. The job `diagnose` fails when `bench` selects nothing or when no option set measured a
row. `codspeed-bench` refuses `--python-arg` when it would report to CodSpeed.

### Web applications

A manual run with the input `web` set measures how many requests per second GraalPy serves compared
with CPython, for a FastAPI, a Flask and a Django application:

```sh
gh workflow run elide-codspeed.yml --ref <branch> -f web=true
```

The job `walltime` does not run then, so nothing is reported to CodSpeed. The job `web-prepare` runs
on the pool. It makes the packages' wheels: GraalPy's with GraalPy's pip, which builds from source or
takes a package's pure Python wheel, as a user's `pip install` would. CPython's come from PyPI, for
the CPython of "CPython baseline". The job also compiles the load generator and runs the whole suite
for a few seconds per phase on both interpreters. The job `web` then measures both interpreters on the
benchmark host, in one job. The comparison goes to the run's summary page (`web-summary.md`); the
artifact `codspeed-web-<attempt>` has `web-summary.json` with every process, every second of every
phase, and the servers' logs. `web` takes about 46 minutes of the host, more than the walltime job, so
it is not part of the measurement of pull requests. The input `web-args` passes more arguments to
`web-bench` on the host, for diagnosis (for example `--framework flask --processes 1`, or `--interpreter
graalpy` to measure GraalPy alone, for instance to compare two builds), and the pool job runs the suite
briefly with the same arguments first.

The applications are in the fork's folder `graalpython/com.oracle.graal.python.benchmarks/python/web`,
with the same endpoints and responses (`webdata.py` has the data):

| Endpoint | Row | What it does |
|---|---|---|
| `GET /plain` | `plain` | `Hello, World!` as text |
| `GET /json` | `json` | a JSON document of 50 items (about 5 kB), built from Python objects per request |
| `POST /echo` | `post` | validates a nested JSON body and returns it with a computed field; an invalid body gets 422 |
| `GET /template` | `template` | an HTML page from the framework's template engine, a loop over 50 items |
| `GET /db?category=books` | `db` | five rows of an in-memory SQLite table, through the framework's data layer |

| Framework | Application | Validation | Templates | Data layer |
|---|---|---|---|---|
| FastAPI | `fastapi_app:app` | pydantic models | Jinja2 | SQLAlchemy ORM in a sync endpoint (FastAPI's thread pool) |
| Flask | `flask_app:asgi_app`: the WSGI app through a2wsgi's adapter, one worker thread | marshmallow | Jinja2 | SQLAlchemy ORM |
| Django 5.2 LTS | `djangoapp.asgi:application`: Django's ASGI handler; sync middleware and views in threads asgiref starts per request (two per request) | Django forms | Django templates | Django ORM |

All three run on uvicorn, one process: uvloop and httptools when they import, else asyncio and h11.
No WSGI server works on both interpreters on the benchmark host:

- **gunicorn** forks its workers, and GraalPy has no `os.fork`.
- **cheroot** (CherryPy's server) calls `fcntl.fcntl`, which GraalPy's `fcntl` module lacks
  (`web-bench` probes it).
- **waitress** runs on both. On the benchmark host and on the pool, though, CPython served Flask and
  Django at 50 to 300 requests per second with a p99 of 150 to 900 ms. On the same host, CPython
  serves Flask at about 3,650 per second through uvicorn, and Flask's db endpoint ran at 3,347 per
  second on waitress itself. With one worker thread, waitress's I/O thread used a full core and the
  worker about 0.3 of one; `--asyncore-use-poll` changed nothing, and four worker threads reached 300
  to 1,000 requests per second. GraalPy's waitress servers were not affected. The cause is not
  established.

So Flask and Django use the ASGI paths their documentation describes for uvicorn. Every request of
Flask and Django, and FastAPI's db endpoint, is handed from the event loop to a thread and back; the
other FastAPI endpoints run on the loop. Flask's thread is a2wsgi's single worker. Django starts two
threads per request, so its rows include starting and ending threads; the per-thread CPU table cannot
show those threads, which end within a phase (it shows their sum as "threads that ended", from the
process's own counters). asgiref's WSGI adapter, which Flask's documentation names,
answers concurrent requests with "CurrentThreadExecutor already quit or is broken" (asgiref 3.13.0)
on both interpreters, so Flask uses a2wsgi. `web-bench --wsgi-server waitress` runs Flask and Django
on waitress (one worker thread) instead, for diagnosis.

The Django project has the middleware of a new project except the ones that need sessions or users,
and no server writes an access log. The database is SQLite's shared-cache in-memory
database, so that every thread of a server sees the table. The versions of all packages are pinned in
the folder's `requirements.txt`, the same for both interpreters.

`.github/elide/web-bench` is the driver. For every framework and interpreter it starts three server
processes, alternating between the interpreters, and in each:

1. It waits for the first successful response, which gives the start-up time.
2. It checks the content of every endpoint, an invalid POST, and the database from eight connections
   at once.
3. It drives the mixed workload, all endpoints in equal shares, for 120 s on GraalPy and 30 s on
   CPython, which is steady after a second: the warm-up of a fresh process.
4. It drives each endpoint alone, 20 s on GraalPy and 10 s on CPython, then checks the content again.
   GraalPy's requests per second vary by 5 to 13 % from one second to the next (collections of up to
   0.4 s, compilations), CPython's by about 1 %; with 10 s phases the 5 s steady window alone gave
   GraalPy's endpoint rows a standard error of 2 to 6 %, as large as their spread between processes.
5. It stops the server and takes its peak RSS and CPU time from `wait4`.

The JSON and the summary page also give the CPU share of every server thread per phase, from
`/proc`.

The load comes from `.github/elide/web-loadgen`, a load generator in C with eight keep-alive
connections and one request in flight on each. It checks the status and body length of every response;
any error fails the job. On the host the client runs on its own physical core and the server on the
others: GraalPy's compiler and garbage collector threads can use them, CPython's single thread cannot.

Every run first measures the client against its own trivial C server with the same pinning. The
summary page states that rate and how far it is above the highest rate measured. It warns when the
client has less than three times the headroom. The JSON has the client's CPU share of every phase. A
self-test checks that a wrong body length is counted as an error.

How the rows are computed:

- The steady state of a phase is its second half. Requests per second is the number of responses in it
  divided by its length; the latency percentiles are those of its responses.
- A row's value is the median over the three processes. The spread next to it is (max - min) / median
  of the processes. It is the spread between processes of one build only: builds of the same source can
  differ more (see "What CodSpeed gets").
- Time to steady state is the first second whose throughput reaches 90% of the steady median second.
  Only the mixed rows start in a fresh process; the endpoint rows follow it and are marked "warm".
- A phase is "not steady" when the two halves of its steady window differ by more than 5%, or when it
  reaches the steady level only in its second half. The summary says in how many processes. On short
  endpoint phases the halves are short, so the flag is sensitive there: with 10 s phases it marked
  about half of the rows, CPython's included.
- GraalPy's mixed rows measure a process still warming up, not its steady state: in a 300 s run FastAPI
  rose from about 1,950 requests per second at 100 s to 2,400 after 255 s, while it was still compiling
  and deoptimizing. The second half of the 120 s phase lies on that curve, so these rows move with how
  fast a build warms up as well as with how fast it serves.
- The warm-up table gives the throughput of the first 5 and 10 s and the curve of a fresh process in
  5-second steps, so that warm-up is reported rather than discarded.

The rows are named `web/<framework>-<row>`: `web/fastapi-json`, `web/flask-template`,
`web/django-db`, `web/django-mixed` and so on. Each also has `s_per_1000_requests`, seconds per 1000
requests (lower is better), the time-like value CodSpeed would need if the rows were reported there.

When GraalPy's pip cannot build a package, or a framework does not import, the row stays in the table
as failed. A missing uvloop or httptools makes uvicorn fall back to asyncio and h11, which the table of
servers states. A server that fails with uvloop and httptools is measured again with the fallback,
with a note. The summary also lists, for each interpreter, the compiled parts in use: MarkupSafe's
speedups and SQLAlchemy's compiled extension are built only for CPython, by those packages' own
choice.

To run it locally (for correctness; numbers belong to the benchmark host):

```sh
cc -O2 -o /tmp/web-loadgen-bin -x c .github/elide/web-loadgen
python3 .github/elide/web-bench --python graalpy=<venv>/bin/python --python cpython=<venv>/bin/python \
  --loadgen /tmp/web-loadgen-bin --output /tmp/web --processes 1 --mixed-seconds 5 --endpoint-seconds 2
```

Each virtual environment needs the folder's `requirements.txt`. `--framework` selects frameworks.
The applications' files carry no copyright header, like those of `packages`.

#### Diagnosis

`web-bench --diagnose` (for example `-f web-args="--diagnose --variants raw-c,raw-py"`) measures the
variants of `.github/elide/web-diagnose.txt` instead of the suite, to find out where a request's time
goes; nothing of it is a row. A variant is one server process per interpreter with its own application
(`raw_app.py`, an ASGI application without a framework, with endpoints that answer in the event loop,
in a pool thread, or in a new thread per request), server stack (uvloop or asyncio, httptools or h11),
number of uvicorn workers, phases (endpoints, connections and seconds per interpreter) and GraalPy
options. Per phase it records what a row records plus each server thread's user and system CPU and
context switches, the CPU of threads that ended, the resident memory, and, when the options ask for
them, GraalPy's collections (`--vm.XX:+PrintGC`), compilations (`--engine.TraceCompilation`) and CPU
sampler output (json with hit times) attributed to the phases; at the end the resident memory by
mapping. The file describes the variants; the summary page has the tables and the artifact
`web-diagnose.json` and the logs.

## Graal from Elide's fork

A branch whose `mx.graalpython/suite.py` imports Graal from `https://github.com/elide-dev/graal`
pins a commit that exists only there. The workflows start from an empty workspace, so
`mx sforceimports` clones the fork and finds it. An existing Graal checkout next to GraalPy that
was cloned from `oracle/graal` fetches from its own remote and does not; fetch the fork once:

    git -C ../graal fetch https://github.com/elide-dev/graal graalpy/c-api-objects

## Runners

All jobs run on Elide's runners, the pool with the label `linux-amd64-cipool`. Set the repository
variable `ELIDE_CI_RUNNER` to use another label.

Upstream's workflow for running the jobs, `ci-matrix-gen.yml`, names GitHub's hosted runners.
`elide-ci.yml` therefore calls `elide-ci-matrix.yml`, a copy that `ci-matrix-sync` generates from
upstream's file with six changes: the runner, a first step that empties the workspace, Python
from `uv` instead of `actions/setup-python`, jobs that stop when their run is cancelled, a step
after the checkout that fetches the commit `scripts/repack-bundled-wheels.py` pins, which the
shallow checkout lacks and `test_repack_bundled_wheels` reads the pip wheel from, and an
`apt-get update` that is retried and then skipped when another process on the runner holds the
lists lock. The runners are on Ubuntu 26.04, for which that action
has no build of the Python versions upstream asks for. Do not edit the copy. The `plan` job fails when it is not what the script would generate.

Elide's runners keep state between jobs, so `elide-ci.yml` does not run for pull requests from
forks. Such a pull request gets no tests until its branch is pushed to this repository.

## Scripts have no file extension

Upstream's style job, which this CI does not run but upstream does, requires an Oracle copyright
header in every `.py`, `.sh`, `.java`, `.c` and `.h` file of the repository. The exceptions are listed in an upstream file, which the fork does not
edit. The scripts in this folder are therefore Python files without the `.py` extension; run them
with `python3 <file>`. `web-loadgen` is the C source of the load generator of the suite "web", also without
an extension; compile it with `cc -x c`.

## Upstream workflows that are switched off

These upstream workflows start by themselves and are of no use to the fork. They are disabled in the
repository settings (Actions, select the workflow, "Disable workflow"), not removed, so their files
stay identical to upstream's.

| Workflow | File | Would run on |
|---|---|---|
| Run CI unittests | `ci-unittests.yml` | every pull request |
| Post Merge Actions | `ci-post-merge.yml` | every pull request |
| Build and deploy website | `build-website.yml` | every pull request and push |
| Run Weekly unittest retagger | `ci-unittest-retagger.yml` | Mondays |
| Weekly Downstream Tests | `downstream-tests.yml` | Mondays |
| Test on exotic platforms | `platforms-tests.yml` | Mondays |

## After merging from upstream

1. Look at the Actions page for workflows that upstream added. They arrive enabled.
2. If the `plan` job of `elide-ci.yml` fails at the check of `elide-ci-matrix.yml`, upstream
   changed `ci-matrix-gen.yml`: run `python3 .github/elide/ci-matrix-sync` and commit the result.
3. If it fails at the job selection, upstream renamed or removed a job: update `ci-jobs.txt`.
4. If the merge conflicts in one of the tag files listed below, take upstream's version and remove
   the `linux-x86_64-github` key from the listed test again.

## Tests that are switched off

Upstream's tag files under `graalpython/com.oracle.graal.python.test/src/tests/unittest_tags` say
on which platforms a standard-library test is expected to pass. A test that does not pass in this
CI loses its `linux-x86_64-github` key there. These are the only edits the fork's CI makes to
upstream's files:

| Tag file | Test | Reason |
| --- | --- | --- |
| `test_asyncio.txt` | `test.test_asyncio.test_events.PollEventLoopTests.test_subprocess_close_after_finish` | hangs until the 600 s timeout, on GitHub's runners and on Elide's |
| `test_datetime.txt` | `test.datetimetester.ZoneInfoTest[America/<zone>]_Fast.test_system_transitions` and `..._Pure...` for the 16 zones in Brazil (32 entries) | the runner's time-zone files and GraalPy's time-zone data disagree by one hour on 31 March 1965; fails on most of Elide's runners, cause not found yet |
