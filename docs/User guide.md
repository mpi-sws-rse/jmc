# JMC user guide: JUnit tests under JMC

This page covers model checking ordinary Java code with JUnit 5 tests. For message-passing programs and conformance
checking, see [must-api.md](must-api.md) and [conformance.md](conformance.md).

## Installation

JMC needs Java 17+ and Gradle 8.4+. A test runs under JMC's agent, which instruments the code under test; the Gradle
plugin `org.mpi_sws.jmc.gradle` adds the library to `testImplementation` and attaches the agent to the test tasks
(see the [README](../README.md#getting-started)).

The library `org.mpi-sws.jmc:jmc` and the agent `org.mpi-sws.jmc:jmc-agent` (0.3.0) are on Maven Central; the plugin
is not yet on the Gradle Plugin Portal. Build it from source and publish it (with the library and the agent) to your
local Maven repository:

```bash
git clone https://github.com/mpi-sws-rse/jmc.git
cd jmc
./gradlew publishToMavenLocal
```

Then add `mavenLocal()` to the repositories of your build and to `pluginManagement.repositories` in
`settings.gradle.kts`. A project without a build yet: [Gradle Example Project Setup.md](Gradle%20Example%20Project%20Setup.md).

## Writing a test

Annotate a JUnit test with `@JmcCheck` and a configuration ([Configuration API.md](Configuration%20API.md)):

```java
package com.example;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class CounterTest {
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "trust")
    void testCounter() throws InterruptedException {
        Counter counter = new Counter();
        Thread t1 = new Thread(counter::inc);
        Thread t2 = new Thread(counter::inc);
        t1.start(); t2.start();
        t1.join(); t2.join();
        assertEquals(2, counter.get());
    }
}
```

The test class must be public, with a public no-argument constructor: JMC creates it by reflection, and a
package-private class fails with "Error creating instance of test class". Use JUnit's assertions, not Java's
`assert`, in a test class that the agent instruments: `assert` gives the class a static initializer, which then runs
before JMC's runtime starts and fails with `ExceptionInInitializerError`. Run it as usual, e.g.
`./gradlew test --tests com.example.CounterTest`. JMC's own integration tests are examples:
`integration-test/src/test/java/org/mpi_sws/jmc/test/CounterTest.java`.

## What fails a test

What the program throws fails the test as follows:

- **The test method itself**, which runs as the main thread: a failed assertion or any other exception that leaves it.
- **Another thread**: an `Error` that ends it, such as a failed assertion. An exception that ends it does not fail the
  test: in Java it ends that thread only.
- **A task of a thread pool**: an `Error` that leaves the task, such as a failed assertion. This holds also if the
  program never calls `get()` on the task's future, or catches the `ExecutionException` that `get()` throws. In Java,
  such a failure can go unnoticed. An exception that leaves the task does not fail the test: it is the result of the
  task, and `get()` throws it as an `ExecutionException`.

An `Error` that the thread or the task catches itself does not fail the test. A call that JMC does not support fails the
test in whichever thread it occurs, and so does an error of JMC itself unless the program catches it. An assumption that
does not hold (`JmcAssume`) is no failure: it halts its thread or task, and whoever calls `get()` on that task. What
the other threads do still counts. The processes of the message-passing API have
[their own rules](must-api.md#failures-finally-assertions).

## Time limits

JMC does not model time. In a check, `Thread.join` and `Future.get` with a time limit are refused ("not supported"): JMC
has no execution in which the time runs out, and would miss what the program does then. `awaitTermination` of a thread
pool never times out: after a shutdown it waits until all tasks have ended and returns `true`; without a shutdown it
returns `false` at once. A failure that needs the time to run out after the shutdown, while tasks still run, is not
found. If the tasks can never end because of a deadlock, the check ends with "not supported": under `trust` and the
estimators built on it for a deadlock on locks, under `random`, `pct` and `fair-pct` for every deadlock
that they find. The same holds for a deadlock after a call that can end a wait in Java but not in JMC, wherever it was in
the execution: `Future.cancel`, `shutdownNow`, `invokeAll`, `invokeAny`, a periodic task, or an interrupt of main or of
a pool's thread. The failure of a thread or task that came before is reported instead. `invokeAll` and `invokeAny` ignore their time limit.

## Threads that main does not join

With the strategy `trust` and the estimators built on it, the other threads run on after main has ended, as in Java, and
the execution ends when none can go on.

- A thread that never ends keeps the execution going until it has more events than `maxEvents`; the
  check is then reported as incomplete. This holds for daemon threads too, which Java stops when the
  other threads have ended. Let the program end such threads, or join them.
- Threads or pool tasks that wait for each other at a join or `get()` after the end of main are not reported: the
  execution counts as completed. While main itself waits, such a deadlock without a lock hangs the check.

The strategies `random` and `pct` end an execution with main. What the other threads would do after
that, a failure included, is not seen: let main join its threads.

## Threads that JMC does not control

JMC controls main, the threads that instrumented code makes with `new Thread` or with an instrumented subclass of it, and
the tasks of the thread pools that it replaces. Virtual threads made by the program are not supported. The JDK and
libraries that are not instrumented have threads of their own, and these can run functions of the program.

- Calls that are known to do this are refused in instrumented code ("not supported"), among them: tasks for a
  `java.util.Timer`, actions of a `java.lang.ref.Cleaner`, parallel streams, `Arrays.parallelSetAll`,
  `Arrays.parallelPrefix`, `Arrays.parallelSort` of an array of objects, and the classes of `java.util.concurrent` that
  JMC does not replace.
- Otherwise the check ends with "not supported: code of the program on a thread that JMC does not control" when such a
  thread reaches an event or a scheduling point, and names the thread. The thread itself goes on as plain Java, so that
  the program does not wait for ever for what it does; the check ends after the running execution. Some operations
  still throw an exception there: a new thread, a task for a thread pool, `join`, `Object.wait`, `tryLock` with a time
  limit, and every call that JMC refuses by name. From 10 seconds after the first refused step of the check, every step
  does. The check can then hang if a library waits for the result of that code. It also hangs if that code waits in a
  library for a task of the program, because main keeps its turn meanwhile.
- A parallel stream that a library starts, or that the program starts by reflection, is refused when a function of the
  program reaches an event in it, also if the calling thread does all the work itself. The same holds for all work that is
  divided by `java.util.concurrent.ForkJoinTask`. A stream that is too small to be divided can be refused too, if
  something else in the JVM has used the common pool before.
- **Not always seen:** a library that gives work to threads of its own only sometimes. If the calling thread happens to do
  all the work, the check can say "completed" although it has not explored the other orders.
- **Not seen:** a thread that gets there only after the last execution has ended, and one that does nothing that is an
  event. Under `random` and `pct`, for example, accesses to array elements are no events by default.

## Array elements

Under `trust` and the estimators, every access to an array element in instrumented code is an event, as an access to a
field is. It adds executions only where threads share elements. The option `arrayElements=false` switches the events off.

If a check with such a strategy finds no failure but has not seen all accesses, its result is "incomplete", with a reason
such as `array elements not tracked in java.nio.ByteBuffer.wrap`: executions can be missing. The log says so, and
`JmcModelCheckerReport.getIncomplete()` returns the reason; a JUnit test still passes. The reasons are:

- The events are switched off, or `instrumentationLevel` is `sync_points_only`.
- A library got an array of the program (as an array; for `Object` see below): what it does with the elements is not
  seen. An array made for the call alone, as for `String.format("%s", x)`, does not count. If the call came in a static
  initializer or before the check, all later checks of the JVM say so. Copy the elements in a loop instead, or let the
  agent instrument the library.
- An enum or a class with a finalizer uses an array: the agent does not change such classes.
- A method is too large for the added code.

JMC knows what these methods do with the elements, so they are no such reason: `clone` of an array, `System.arraycopy`,
`toArray(T[])` of a collection, `getChars`, `String.valueOf(char[])`, a string made of a whole `char[]` or `byte[]`, and
`fill`, `setAll`, `sort`, `copyOf`, `copyOfRange`, `equals`, `hashCode` and `toString` of `java.util.Arrays`. Java does not
say in which order they use the elements. A check explores one order: from the first to the last, where `arraycopy` writes
each element before it reads the next, and `sort` reads all before it writes. What another order would show is not found.

Not noticed, so the check says "completed": an array that a library returns and still uses, such as `ByteBuffer.array()`,
an array that a library gets inside another object, and an array that is passed as `Object`, except to the methods that are known to use it, such as `Array.get`, and to
Scala's library, which gets generic arrays in this way. (`Option`, tuples and functions only pass it on and do not count.)

`random`, `pct` and `fair-pct` have no events for array elements and do not say so: they do not switch threads there.

## Instrumented code outside a check

A test can call instrumented code before a check, between two checks and after the last one, for example to prepare the
input. That code runs as plain Java: its steps are no part of any execution, and no strategy chooses anything in it.
`Random` gives random numbers there. Locks and `synchronized` exclude the threads of the test from each other, and the
operations of the atomic classes are atomic. What JMC refuses in a check, such as `Semaphore` or `LockSupport`, works too.

Creating or starting an instrumented thread, giving a task to a thread pool, `Object.wait`, `join` and `tryLock` with a time limit
need the scheduler. Outside a check they throw `JmcUnsupportedFeatureException` ("not supported outside a check").

No thread may hold a lock or a monitor that instrumented code has taken when a check starts: the check is refused then.
This section does not cover a thread of the test that runs instrumented code while a check runs.

**Static fields.** Every execution runs the static initializers again. So what a set-up before the check leaves in a
static field is gone, and an object that it got from one is no longer the object in the field. The check ends with "not
supported" and names the field if it reads a static field that

- instrumented code outside a check has written, for example `Config.limit = 3` in a set-up, or
- such code has read, if the object can change: `Registry.LISTENERS.add(...)`, a static lock, atomic or array, or the
  state of a Kotlin or Scala `object`; then also every other static field of that class whose object can change.

Move such a set-up into the check. An assertion after an earlier check counts like a set-up for the next one. A field
passes if its object cannot change (a string, a number, an enum constant, an object with only such final fields, an
immutable collection of Scala other than `ArraySeq` and `LazyList`) or is a logger. The code of a static initializer
that runs again does not count.

Lost without a message: a set-up by code that JMC does not instrument, such as an enum or a test class that is not
instrumented, or by reflection (both are seen with `jmcManagedStatics=on`, reflection through `Field.get` and `Field.set`); every such set-up with `instrumentationLevel=sync_points_only`; what the set-up changes in a logger, such as its
level or the messages that a logger of your own keeps; an
object or a value that the initializer of one class puts into a static field of another; and the identity of an object that cannot
change, if a program compares it or locks it.

## Visualizing the execution graphs

With the `trust` strategy and `debug = true`, JMC records the execution graphs in the report directory
(`build/test-results/jmc-report/` by default). To view them, run from the root of the JMC repository:

```bash
./scripts/visualize_graphs.sh <relative-path-to-graph-files>
```

for example `./scripts/visualize_graphs.sh core/build/test-results/jmc-report/`. The script starts a local web
server; open `http://localhost:8000`.
