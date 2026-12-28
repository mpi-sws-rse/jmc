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
test in whichever thread it occurs. So does an exception of the strategy itself on an operation of the program, even if
the program catches it: the strategy has lost an event, so the rest of the exploration cannot be trusted. An `Error`
thrown there counts as one of the program, so it does not fail the test if the program catches it. An assumption that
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

## Random numbers

A `JmcRandom` gets its numbers from the strategy under `random`, `pct`, `fair-pct`, `mp-random` and the estimators built
on `random`. They try some values, not all. A seed given to `JmcRandom` is ignored. The strategies `trust`, `must`, `jmt`
and `mp-state`, and those built on them, do not give any numbers: the check ends with an error that names the event
`REACTIVE_EVENT_RANDOM_VALUE`. Under `must`, use `Nondet`: every choice is explored.

**Not noticed:** random numbers of Java itself, such as `java.util.Random`, `Math.random()` and `ThreadLocalRandom`. No
strategy chooses or records them. A check tries the values that happen to come, and it can say "completed" although
another value fails.

## Visualizing the execution graphs

With the `trust` strategy and `debug = true`, JMC records the execution graphs in the report directory
(`build/test-results/jmc-report/` by default). To view them, run from the root of the JMC repository:

```bash
./scripts/visualize_graphs.sh <relative-path-to-graph-files>
```

for example `./scripts/visualize_graphs.sh core/build/test-results/jmc-report/`. The script starts a local web
server; open `http://localhost:8000`.
