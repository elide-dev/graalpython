# Embedding Python in Java

This guide shows you how to embed Python code directly in Java applications using GraalPy.
You can use GraalPy with any JDK (GraalVM JDK, Oracle JDK, or OpenJDK).

GraalPy provides dedicated Maven and Gradle plugins that handle all the complexity for you.
If you are using other build systems (Ant, Make, CMake), manual configuration is required.

## Maven Quick Start

The fastest way to get started is with GraalPy's Maven archetype, which generates a complete starter project for you.

1. Generate a new project using the GraalPy Maven archetype:

   ```bash
   mvn archetype:generate \
     -DarchetypeGroupId=org.graalvm.python \
     -DarchetypeArtifactId=graalpy-archetype-polyglot-app \
     -DarchetypeVersion=25.6.5.1
   ```

   This generates the following project structure:

   ```bash
   └── polyglot-app
       ├── pom.xml
       ├── src
       │   └── main
       │       ├── java
       │       │   └── com
       │       │       └── example
       │       │           └── Main.java
       │       └── resources
       └── target/
   ```

2. Build a native executable using the [GraalVM `native-image` tool](https://www.graalvm.org/latest/reference-manual/native-image/) that was added for you automatically:

    ```bash
    mvn -Pnative package
    ```

3. Once completed, run the executable:

    ```bash
    ./target/polyglot_app
    ```

    You should see "hello java" printed to the console.

The generated project includes everything you need: the [GraalVM Polyglot API](https://www.graalvm.org/sdk/javadoc/org/graalvm/polyglot/package-summary.html) for Python execution, Python virtual environment management, and examples showing how to integrate Python packages.
The generated _pom.xml_ and Java code are well-documented with explanations of all features.

For advanced plugin configuration, deployment options, and dependency management, see the [Embedding Build Tools](Embedding-Build-Tools.md) guide.

### Cross-Platform Distribution

For creating cross-platform JARs with native Python packages, see the [Virtual Filesystem deployment section](Embedding-Build-Tools.md#virtual-filesystem) in the Build Tools guide.

## Gradle Quick Start

If you prefer Gradle, here is how to set up a new project with GraalPy embedding:

1. Create a new Java application with Gradle:

    ```bash
    gradle init --type java-application \
                --project-name interop  \
                --package interop \
                --no-split-project
    ```

    This generates the following project structure:

    ```bash
    └── app
        ├── build.gradle
        └── src
            └── main
                ├── java
                │   └── interop
                │       └── App.java
                └── resources
    ```

2. Add GraalPy dependencies to your _app/build.gradle_ file.
    - Include the GraalPy support and the [GraalVM Polyglot API](https://www.graalvm.org/sdk/javadoc/org/graalvm/polyglot/package-summary.html) in the `dependencies` section:

        ```gradle
        implementation("org.graalvm.polyglot:polyglot:25.6.5.1")
        implementation("org.graalvm.python:python-embedding:25.6.5.1")
        ```

3. Replace the _App.java_ content with this simple Python embedding example:

    ```java
    package interop;

    import org.graalvm.polyglot.*;
    import org.graalvm.python.embedding.GraalPyResources;

    class App {
        public static void main(String[] args) {
            try (var context = GraalPyResources.createContext()) {
                System.out.println(context.eval("python", "'Hello Python!'").asString());
            }
        }
    }
    ```

4. Run the application with Gradle:

    ```bash
    ./gradlew run
    ```

    The application prints "Hello Python!" to the console.

    > **Note**: GraalPy's performance depends on the JDK you are using. For optimal performance, see the [Runtime Optimization Support](https://www.graalvm.org/latest/reference-manual/embed-languages/#runtime-optimization-support) guide.

## Adding Python Dependencies

To use third-party Python packages like NumPy or Requests in your embedded application:

Configure the GraalPy Maven or Gradle plugin with the packages your application needs.
The plugin installs packages into a managed virtual environment, and `GraalPyResources` configures the Python context to import from it.

### Maven

Add the Python embedding dependency and GraalPy Maven plugin configuration to your _pom.xml_ file:

```xml
<dependencies>
    <dependency>
        <groupId>org.graalvm.python</groupId>
        <artifactId>python-embedding</artifactId>
        <version>25.6.5.1</version>
    </dependency>
</dependencies>

<build>
    <plugins>
        <plugin>
            <groupId>org.graalvm.python</groupId>
            <artifactId>graalpy-maven-plugin</artifactId>
            <version>25.6.5.1</version>
            <executions>
                <execution>
                    <configuration>
                        <packages>
                            <package>termcolor==2.2</package>
                        </packages>
                    </configuration>
                    <goals>
                        <goal>process-graalpy-resources</goal>
                    </goals>
                </execution>
            </executions>
        </plugin>
    </plugins>
</build>
```

### Gradle

Add the GraalPy Gradle plugin and configure dependencies in _app/build.gradle_:

```gradle
plugins {
    id "java"
    id "application"
    id "org.graalvm.python" version "25.6.5.1"
}

dependencies {
    implementation("org.graalvm.python:python-embedding:25.6.5.1")
}

graalPy {
    packages = ["termcolor==2.2"]
}
```

Then use the Python package from Java:

```java
package interop;

import org.graalvm.polyglot.*;
import org.graalvm.python.embedding.GraalPyResources;

class App {
    public static void main(String[] args) {
        try (Context context = GraalPyResources.contextBuilder().build()) {
            String src = """
            from termcolor import colored
            colored_text = colored("hello java", "red", attrs=["reverse", "blink"])
            print(colored_text)
            """;
            context.eval("python", src);
        }
    }
}
```

For complete plugin configuration options, deployment strategies, and dependency management, see [Embedding Build Tools](Embedding-Build-Tools.md).

### Supporting Legacy Private Keys

BouncyCastle is optional for GraalPy embeddings. Add the following dependency only if the application must load legacy version 0 or 1 RSA, DSA, or EC private keys:

```xml
<dependency>
    <groupId>org.graalvm.python</groupId>
    <artifactId>python-bouncycastle-support</artifactId>
    <version>25.6.5.1</version>
</dependency>
```

For Gradle, use `implementation("org.graalvm.python:python-bouncycastle-support:25.6.5.1")`.

### Configuring Individual Sources

Set the context option `python.OptimizationLevel` to `0` (default), `1`, or `2` to select the default optimization level. Level `1` removes assertions and sets `__debug__` to `False`; level `2` also removes docstrings. The existing boolean option `python.PythonOptimizeFlag=true` remains an alias for level `1`.

Embeddings can set options on an individual `Source` without changing the entire context. Set `python.Optimize` to `0`, `1`, or `2` to select the optimization level for a source, overriding the context default. The default value `-1` inherits the context optimization level. Set `python.NewGlobals=true` to execute a source with a fresh globals dictionary instead of the main module globals.

## Other Build Systems (Ant, CMake, Makefile)

If you are using build systems like Ant, Makefiles, or CMake that do not directly support Maven dependencies, you can still use GraalPy.
Projects like [Apache Ivy&trade;](https://ant.apache.org/ivy/history/master/tutorial/start.html) can resolve Maven dependencies for these systems, you might prefer a simpler approach.
GraalPy provides a tool to download the required JAR files directly.

### Manual Setup

1. Set up your project structure with a directory for dependencies:

    ```bash
    ├── lib/           # JAR dependencies
    │   └── *.jar
    └── src/           # Your Java source files
        └── *.java
    ```

2. Download GraalPy dependencies using the bundled tool:

   First, [install GraalPy](Standalone-Getting-Started.md#installation) and ensure `graalpy` is in your PATH.

   Then run the appropriate command for your system:

    **On Linux/macOS:**

    ```bash
    export GRAALPY_HOME=$(graalpy -c 'print(__graalpython__.home)')
    export GRAALPY_VERSION=$(graalpy -c 'import __graalpython__; print(__graalpython__.version)')
    "${GRAALPY_HOME}/libexec/graalpy-polyglot-get" -a python -o lib -v "${GRAALPY_VERSION}"
    ```

    **On Windows (PowerShell):**

    ```powershell
    $GRAALPY_HOME = graalpy -c "print(__graalpython__.home)"
    $GRAALPY_VERSION = graalpy -c "import __graalpython__; print(__graalpython__.version)"
    & "$GRAALPY_HOME/libexec/graalpy-polyglot-get" -a python -o lib -v "$GRAALPY_VERSION"
    ```

    This downloads all required GraalPy JARs into your _lib_ directory.

3. Write your embedding code:

    ```java
    import org.graalvm.polyglot.*;

    public class Hello {
        public static void main(String[] args) {
            try (var context = Context.newBuilder()
                    .option("engine.WarnInterpreterOnly", "false")
                    .build()) {
                System.out.println(context.eval("python", "'Hello Python!'").asString());
            }
        }
    }
    ```

   Make sure your build system includes all JARs from the _lib_ directory in the classpath.

## Flush pending file writes before cancellation

Use a Python `with` statement to close files and handle write errors in your application.
Elide GraalPy attempts to flush pending writes when it collects a file wrapper and after exit handlers run during normal shutdown.
This includes writes through `open(fd, ..., closefd=False)` while the descriptor is still valid.
The caller remains responsible for closing that descriptor.
GraalPy can flush earlier when the program truncates the file, opens it for append, or replaces a borrowed descriptor.
It also limits the number of pending writers.

If your embedder runs exit handlers manually and then cancels the context, call `__graalpython__.flush_open_writers()` after those handlers and before cancellation.
This function leaves files open and ignores flush errors.
Cancellation and `os._exit()` skip the normal file flush.

## Defer collection effects during replay

For replay, use `Context.newBuilder("python").allowExperimentalOptions(true).option("python.HoldCollectorActions", "true")` before building the context.
The option defaults to `false` and can differ between contexts on the same engine.

Collection still clears weak references, but it does not invoke their callbacks, flush pending file writes, or release resources tracked by GraalPy's shared finalizer.
During normal shutdown, `weakref.finalize` still runs its exit handlers and GraalPy flushes pending writes.
The context releases deferred resources when it closes.
Explicit flushes and closes still work, as do the file ordering and pending writer limits described above.
Close files explicitly during long replays to avoid running out of descriptors.

## Control guest time and random seeds in Elide GraalPy

Implement `org.graalvm.polyglot.GuestClock` and pass it to `Context.newBuilder("python").guestClock(clock)`
to configure guest time on a polyglot context. Close the returned context when you finish.
You can reuse the builder, reset the setting with `.guestClock(null)`, or share an engine across contexts with different clocks.
Inner contexts inherit both the guest clock and any configured random seed supplier.

Return Unix epoch nanoseconds from `epochNanos()` and a nondecreasing counter from `monotonicNanos()`.
Python uses the first value for calendar time and the second for elapsed time.
The performance counter starts when the context initializes (or when a preinitialized context is patched).
By default the process counter estimates elapsed time outside sleep.
Overlapping sleeps count once, so the estimate pauses while any thread sleeps.
Override `processTimeNanos()` to supply an independent process CPU clock.
Return nonnegative, nondecreasing values for the lifetime of the context.
Override `threadTimeNanos()` to model thread CPU usage separately.
Implement `sleepNanos(long)` to advance virtual time or wait for your scheduler. Python releases the GIL during this callback.

Make callbacks thread-safe and avoid reentering Python. Host I/O deadlines, engine timeouts, native libraries and external processes
continue to use host time. Building a context without a guest clock retains the standard clock behavior.

For deterministic development runs, pass a `java.util.function.LongSupplier` to `builder.randomSeedSupplier(randomSeeds)`
(independently of `guestClock`).
GraalPy uses one supplied integer seed when the `random` module initializes its generator,
when constructing `random.Random()`, or when calling `seed()` or `seed(None)`.
Explicit seeds, draws, and state restoration leave the supplier untouched.
Cryptographic/secure randomness (`os.urandom`, `secrets`, `random.SystemRandom`), hash initialization, and TLS retain their existing sources.
Pass `.randomSeedSupplier(null)` to restore default seeding on a reused builder.

Because `guestClock` and `randomSeedSupplier` live on `Context.Builder`, polyglot contexts share the same clock and seed source across participating languages and inner contexts, and compose directly with `ElidePosixSupport.createContext(builder, host)`.

For a live context, keep the clock and seed supplier objects stable. If their host state needs
replacement, pause guest execution and drain outstanding callbacks first. Preserve the monotonic
origin and elapsed time so pending timers and performance counters stay aligned. Existing Python
generators keep their state. The new seed source applies to future implicit seeds.

### Drive asyncio timers with the guest clock

For a development context whose `GuestClock.sleepNanos` advances monotonic time, opt into a selector loop per run.

```python
import asyncio
import graalpy_asyncio

asyncio.run(main(), loop_factory=graalpy_asyncio.loop_factory)
```

For ordinary `asyncio.run(main())` calls, the embedder can run
`context.eval("python", "__import__('graalpy_asyncio').install()")` once before guest code.
This sets the policy for future default loops in that Python context, deferring setup until asyncio loads.
Repeated installation is safe. Existing loops and explicit loop factories keep their behavior.

The loop polls ready I/O first. With no ready events and a finite timer, it calls `time.sleep` to
advance the guest clock to the next deadline and polls again. **Virtual timers can expire before
external I/O becomes ready.** Waits without a timer still block on real I/O. Direct socket and
selector timeout settings retain their host behavior.

## Supply the POSIX backend from an embedder

Extend `com.oracle.graal.python.runtime.ElidePosixSupport` in your host. The Python language JAR
exposes the complete typed [PosixSupport API](../../graalpython/com.oracle.graal.python/src/com/oracle/graal/python/runtime/PosixSupport.java).
The compiler requires implementations for the entire surface, including the platform-specific
methods. Report unsupported operations with the errors specified on each method.

```java
static Context openPython(Context.Builder builder, ElidePosixSupport host) {
    return ElidePosixSupport.createContext(builder, host);
}
```

This selects `python.PosixModuleBackend=elide` and initializes Python on the calling thread.
Each live context retains its own implementation, including when contexts share an engine.
During image pre-initialization GraalPy uses temporary emulated resources. Supply the host when
restoring the context. Keep its resources alive until the context has closed and finalizers have run.

### Implement the host contract

- GraalPy calls the typed methods directly. There is no operation lookup, native POSIX library
  fallback or required future on the fast path. Apply `@TruffleBoundary` to operation overrides.
- Return a stable `PosixSupport.Capabilities` describing effective IDs, wait flags, Unix sockets,
  signals, native descriptors and memory mappings. Expose native descriptors or pointers only if
  they are valid for use by native extensions. Define descriptors 0, 1 and 2 for your standard streams.
- Paths preserve filesystem bytes on POSIX, including undecodable filenames. Use
  `getRawPathData` and `createRawPath` for paths, and `getRawStringData` and `getRawStringLength`
  for C strings. Windows wide paths use UTF-16LE. Keep embedded NUL checks intact. Use
  `EncodedPwdResult` for password entries. Respect the logical length of each `Buffer`.
- Convert OS failures to `PosixErrnoException` using the errno captured by the issuing thread.
  Preserve short transfers and EOF. Implement `writeSignalWakeupByte` as a nonblocking operation
  that can run outside the context on the signal dispatcher.
- The host supplies CPU count, load averages, page size, resource limits and `os.urandom`.
  Fill the entire requested buffer with cryptographically secure randomness or raise a POSIX error.
  An explicit `python.CpuCount` option takes precedence. Translate GraalPy's exported
  `resource.RLIMIT_*` IDs to host values and use `Long.MAX_VALUE` for `resource.RLIM_INFINITY`.
  GraalPy currently gives `RLIMIT_AS` and `RLIMIT_RSS` the same ID.
- Python signal dispositions are local to the context. Use `attachSignals` and `detachSignals`
  to route external signals to the correct `SignalSink`. Override
  `handlerChanged(sink, signum, handled)` to subscribe on the first interested sink and
  restore the previous process disposition when the last one releases the signal.
  Callables and `SIG_IGN` both request routing. Switching between them or changing the
  wakeup descriptor leaves the subscription unchanged. GraalPy reports initial handlers
  after attachment and releases outstanding subscriptions before detachment.
  A host dispatcher thread may call
  `sink.deliver(signum)`. This can queue a Python handler and write the wakeup byte.
  The host decides the action for `DEFAULT`. A detached sink returns `CLOSED`.
- The backend is trusted. By default it requires native, file, socket and process access. Override
  `acceptsAccess` only with a host that enforces the actual permissions on each operation.
  A true `fileIO` flag can describe a custom filesystem. Bind the embedder's own policy when
  constructing the host and honor redirects and restrictions, including on inherited descriptors.
  The context builder still controls the initial environment and Truffle file access for imports.

### Bind redirected standard streams

Use a separate `ElidePosixSupport` instance for each context with redirected streams.
Override the inherited `setEnv(TruffleLanguage.Env env)` method. GraalPy calls it after checking
the host access policy, including when restoring a preinitialized context. Bind descriptors 0, 1
and 2 to `env.in()`, `env.out()` and `env.err()` in the host's descriptor table. These streams
belong to the embedder. Closing a descriptor should release its binding and preserve other aliases.

Resolve reads, writes, status queries, polling and child-process inheritance through that table.
For example, after `saved = os.dup(1)` and `os.dup2(2, 1)`, writes to `saved` still reach the
original output while writes to 1 reach the error stream. A child process needs host-provided
descriptors or pipes. Drain captured child output before reporting completion to the guest.

The [stream binding test](../../graalpython/com.oracle.graal.python.test/src/com/oracle/graal/python/test/interop/ElidePosixSupportTest.java)
exercises descriptor replacement, close and reuse across two contexts on one engine.
The [descriptor adapter](#submit-descriptor-io-with-the-revision-4-adapter) also supports
per-context output redirection. It continues to use real process descriptors.

### Bind a Myna operation

Generate the platform bindings in your host build. For example, this Myna 0.31.0 seam declares
a Linux x64 process ID query.

```text
module host abi=1 target=x86_64-unknown-linux-gnu java_package=demo java_class=ProcessNatives
import getpid symbol=getpid return=i32 error=no_failure native_leaf=false@explicit_contract
end
```

Run `myna generate host.seam --out generated` and compile the generated Java 25 FFM class.
Resolve the binding once at run time so that native addresses stay out of the image heap.
The following override belongs in the host implementation.

```java
private final ProcessNativesFFM.LibraryBinding libc =
        new ProcessNativesFFM.LibraryBinding(Linker.nativeLinker().defaultLookup());

@Override
@TruffleBoundary
public long getpid() {
    try {
        return libc.getpid();
    } catch (RuntimeException | Error e) {
        throw e;
    } catch (Throwable e) {
        throw new IllegalStateException("getpid downcall failed", e);
    }
}
```

Enable native access for the module performing FFM calls. GraalPy has no build dependency on the
host's binding generator.

### Reuse a stable process identity

By default, each call to `os.getpid()` queries the host. If the host controls process changes,
it can publish the current PID once and let GraalPy optimize repeated reads.

```java
host.setStableIdentity(new ElidePosixSupport.Identity(host.getpid()));
```

This leaves user and group IDs dynamic. To publish additional stable fields, use
`Identity(pid, uid, euid, gid, egid)` and pass `-1` for each field that requires a live query.
Parent PID and supplementary groups always use live queries. All contexts sharing a host share
its snapshot.

Quiesce guest execution and call `host.invalidateIdentity()` before a fork, checkpoint and
restore, or any change to a published field. This invalidates optimized reads and restores live
queries. Publish a fresh snapshot after the transition if the new values will remain stable.
Leave fields dynamic if native extensions or other code can change them outside your control.

### Integrate a completion queue

Return synchronous results immediately. For pending work, submit once and call
`ElidePosixSupport.await(slot)` from the entered Python thread. The slot implements
`ElidePosixSupport.Pending`. GraalPy releases the GIL if held and reacquires it on exit.
An interruptible wait may run repeatedly on the same submission so Truffle can process safepoints.
When a wait unwinds, `cancelAndDrain()` must stop all access to borrowed buffers before returning.
Keep native buffers owned by the queue through completion. Never enter Python from a completion callback.

Override `useVirtualThreads()` to opt Python-created workers into virtual threads. Your embedder
chooses the thread that enters the context. The default remains platform threads.
Virtual-thread contexts reject C extension imports by default.
To opt in to native extensions with virtual threads, also override
[`nativeThreadFactory()`](Embedding-Native-Extensions.md#java-virtual-threads).

Python calls `sleepNanos` with the GIL released. If you also install a Python clock with
`ElidePosixSupport.createContext(builder, host, clock::createContext)`, the clock handles sleep.

## Keep Native Extensions on a Session Owner

Starting with Elide GraalPy 25.7.0-elide.11, an embedder running on a virtual thread can use
`com.oracle.graal.python.runtime.ElidePythonSession` from the Python language JAR.
Each session creates a dedicated platform thread for its context, including initialization, guest turns and shutdown.
Pass a factory that builds a fresh context on that thread.
Keep `useVirtualThreads()` disabled for Python-created workers.

```java
var access = org.graalvm.polyglot.PolyglotAccess.newBuilder().allowEval("python", "js").build();
try (var session = ElidePythonSession.open(() -> Context.newBuilder("python", "js")
        .allowPolyglotAccess(access).build())) {
    int answer = session.call(python -> {
        var child = session.javaScript();
        var source = com.oracle.truffle.api.source.Source.newBuilder("js", "40 + 2", "answer.js").build();
        return python.asValue(child.evalPublic(null, source)).asInt();
    });
}
```

Configure the factory with the permissions and POSIX implementation your application requires.
The [native extension requirements](Embedding-Native-Extensions.md) still apply.
A Python-only session can omit `"js"`.
For nested JavaScript, include GraalJS, permit JS on the parent builder, and initialize JS only in the lazily created child.
The child inherits the parent’s language evaluation policy and keeps the default inner-context settings for other privileges.
Install the child's realm configuration and dispatch timers and Promise jobs on the owner.
The session closes its child before closing Python.
Finish any work that needs both languages before closing the session.

Calls from the owner run inline so a callback from C can reenter Python or JS.
Pass detached results to callers and keep guest handles on the owner.
A Python worker holding the GIL cannot wait for a turn on its own session.
A close request inside a callback stops new submissions and defers shutdown until accepted calls finish.
Close from outside the session to wait for shutdown and observe any cleanup failure.
Interrupting a waiter preserves its interrupt status after completion.
It cannot force a native call to return.

## Submit descriptor I/O with the revision 4 adapter

Starting with Elide GraalPy 25.7.0-elide.7.4, an unrestricted embedder can implement
`com.oracle.graal.python.runtime.ElidePosixBackend` to queue reads and writes on host file descriptors.
Call `adapter.createContext(builder)` to select `python.PosixModuleBackend=elide` and initialize Python.
To combine an adapter and a guest clock, use `adapter.createContext(builder, clock::createContext)`.
Close the returned context before shutting down the host queue.

Implement `read(fd, target)` and `write(fd, source)` as thread-safe submissions.
Complete each stage with the transferred byte count or a negative host errno.
GraalPy releases the GIL and waits for completion, including when the waiting thread is interrupted.
Return promptly from submission, never reenter Python, and stop accessing the buffer before completing the stage.
GraalPy supplies a private copy for writes and maps failed stages and invalid counts to `EIO`.

Use this option only with unrestricted native, file, socket, and process access.
The backend uses real host descriptors, including standard input, output, and error.
File opening and networking still call the native backend directly.
The embedder remains responsible for policy and for keeping contexts that load native extensions on platform threads.
Keep the Java backend for restricted contexts.

### Capture redirected output in the descriptor adapter

Use a separate adapter for each context. Implement `isRedirectedStream(fd)` for each captured output binding.
When `onDup(source, target)` runs, copy the source binding to the target.
Remove any previous target binding if the source has none. Drop a binding on `onClose(fd)`.
GraalPy reports a captured output as a blocking, writable pipe for status queries, `select`, and POSIX `poll`.
It still checks the readiness of ordinary descriptors in the same operation.
Captured output behaves as a blocking write-only stream.
On POSIX, `F_GETFL` reports `O_WRONLY`.
Attempts to enable nonblocking mode or set unsupported flags fail with `EINVAL` and leave the underlying descriptor and its real aliases unchanged.

By default, children inherit process descriptors. To capture their output, return a
`ChildProcesses` implementation from `childProcesses()`. Keep its callbacks thread-safe and outside Python.

* For POSIX subprocesses, `capture(sourceFd, reader)` receives a borrowed pipe reader. Duplicate it onto
  a descriptor above 2 with close-on-exec before returning, snapshot the current output binding,
  and start draining concurrently. Return a callback that flushes pending output and closes your
  duplicate when GraalPy observes child exit, abandons the launch or disposes of the context.
  Bound the wait even when the child or its descendants still hold a writer.
  Release outstanding resources on host shutdown. This hook does not intercept the Windows `_winapi` process launcher.
* For `os.system`, `system(command, captureStdout, captureStderr)` receives the command bytes without
  a terminator. Preserve the platform shell and environment and redirect only the indicated streams.
  Complete the stage after draining output and reaping the child. Return the native result, including
  the raw wait status on POSIX, or `-1` on failure.
