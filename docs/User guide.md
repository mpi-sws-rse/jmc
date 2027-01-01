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
does not hold (`JmcAssume`) is no failure. The rule: a failed assumption stops the task there for good, and its clean-up
counts for nothing. What the task did before, and what the other threads do, counts. The task keeps its locks and
monitors, and a thread that joins it waits for ever; such an execution counts as blocked. Its `finally` blocks run only
when the execution is over, and nothing in them is a failure, with one exception: if the memory or the stack of the JVM
runs out there, the test fails, because JMC itself may have been cut short. A loop there that catches every `Throwable`
can keep the check from ending. If another thread waits for the stopped task in a way that Java can end, by
`awaitTermination` with a time limit, or after `shutdownNow` or `Future.cancel`, the test ends with "not supported": JMC
has no execution in which that wait ends. A static field that such a block writes and no static initialiser sets keeps
the value for the next execution, as after any other write. If such a block is the first code of all that uses a class,
the static initialiser of the class runs to its end. If it starts a thread, waits, uses the message-passing API or
throws an exception there, the test ends with "not supported"; if that happened after its last execution, a later test
in the same JVM that uses the class fails with `NoClassDefFoundError`. Under `trust` such a first use can end the test with
"it did not repeat an execution"; the class can be used all the same, and the next run of the test in the JVM does not
say so. The estimation strategies do not follow the rule; there the other threads see the clean-up.
The processes of the message-passing API have [their own rules](must-api.md#failures-finally-assertions).

## Time limits

JMC does not model time. In a check, `Thread.join` and `Future.get` with a time limit are refused ("not supported"): JMC
has no execution in which the time runs out, and would miss what the program does then. `awaitTermination` of a thread
pool never times out: after a shutdown it waits until all tasks have ended and returns `true`; without a shutdown it
returns `false` at once. A failure that needs the time to run out after the shutdown, while tasks still run, is not
found. If the tasks can never end because of a deadlock, the check ends with "not supported": under `trust` and the
estimators built on it if a thread waits for a lock or for a notification, under `random`, `pct` and `fair-pct` for every deadlock
that they find. The same holds for a deadlock after a call that can end a wait in Java but not in JMC, wherever it was in
the execution: `Future.cancel`, `shutdownNow`, `invokeAll`, `invokeAny`, a periodic task, or an interrupt of main or of
a pool's thread. The failure of a thread or task that came before is reported instead. `invokeAll` and `invokeAny` ignore their time limit.

## Conditions, and tasks that wait for a worker

- **Conditions**: `await()` and `awaitUninterruptibly()` of a condition of a `ReentrantLock` work under `trust`,
  `random`, `pct`, `fair-pct` and `jmt`. Under the estimators built on `trust`, `must`, `mp-state` and `mp-random`, and when graph
  coverage is measured, they are refused ("not supported"). A wait with a time limit is refused under every strategy. A call of
  `interrupt()` on a waiting thread is refused, and an interrupt by a library is not modelled. A signal that comes
  before the wait is lost, as in Java. If main then waits without end, `jmt` reports a deadlock; `random`, `pct` and
  `fair-pct` count the execution as blocked, log the deadlock and go on, so the check can pass. `trust` counts an
  execution in which any thread waits without end as blocked, and goes on too.
- **Pools under `trust`, `trust-estimation`, `wg-trust-estimation` and `testor`**: a task that finds no free worker ends
  the check as incomplete ("a task has to wait for a worker of a thread pool"), because the order in which such tasks
  start is not explored. This holds for pools with two or more workers, and for a scheduled pool also with one. Use a
  pool with as many workers as tasks, or the strategy `random` or `pct`, which do not explore every execution. In a pool
  with one worker made by `newFixedThreadPool` or `newSingleThreadExecutor` tasks can wait: they run in the order of
  their submission. Under these four strategies, `isTerminated()` of any pool that is shut down ends the check as
  incomplete, unless the same thread has called `awaitTermination()` after the shutdown and before it.

## wait and notify under trust

`trust` explores programs with `wait()`, `notifyAll()` and `notify()`. An execution in which a thread waits for ever is
counted as blocked and is no failure, also if main has ended or the thread is a daemon thread. A thread that a false
assumption has stopped sends no more notifications and does not wait. The check ends with "not
supported" at a `notify()` while several threads wait on the object, at a wait with a time limit, and at a wait on a
`Thread` object. The estimators built on `trust` refuse every wait.

## Threads that main does not join

With the strategy `trust` and the estimators built on it, the other threads run on after main has ended, as in Java, and
the execution ends when none can go on.

- A thread that never ends keeps the execution going until it has more events than `maxEvents`; the
  check is then reported as incomplete. This holds for daemon threads too, which Java stops when the
  other threads have ended. Let the program end such threads, or join them.
- Threads or pool tasks that wait for each other at a join or `get()` after the end of main are not reported: the
  execution counts as completed. While main itself waits, such a deadlock without a lock hangs the check.
- When an execution ends, JMC stops the threads that still wait, the one created last first. If the clean-up code
  (`finally`, `catch`) of such a thread waits, by `join()` or `Future.get()`, for a thread or a pool's task that has not
  ended, JMC stops it again there.

The strategies `random`, `pct` and `fair-pct` end an execution with main. What the other threads would do after
that, a failure included, is not seen: let main join its threads. Such a thread still runs its `finally` blocks when it is
ended, and the next execution begins when it has ended. If it does not end, the check ends with "not supported: a thread
that main has not joined and that does not end with its execution". It names the thread and one of three reasons:

- The thread catches the error by which JMC ends it, again and again (10,000 times, also if it would end later).
- It waits without a time limit for a lock that is never given back, such as the lock of a library that main has kept.
- It still runs after a time limit, 10 s. The system property `jmc.reset.threadWaitMillis` changes the limit.
  For a process of the message-passing API the limit is at least 30 s.

The same holds for a task of a thread pool; the thread is then the worker that runs it. It also holds for a second check in
the same JVM, which waits for the threads and processes that an earlier check has left and is refused if one does not end.

A second `start()` of a thread throws `IllegalThreadStateException`, as in Java. If another thread has made the first one, the
check refuses it, also when a join fixes the order: which of the two fails is no event.

## Thread names

The main thread is called `main` in a check. A thread that the program does not name, and a thread of a pool, gets a
name of the JDK's form, `Thread-N` or `pool-N-thread-M`. A strategy that repeats an execution finds the same names,
except `M` in a pool with several threads. The numbers can differ from the JDK's: main's first unnamed thread is
`Thread-2`, and the first one that this thread creates is `Thread-2001`. JMC does not call the `ThreadFactory` of a pool,
so the names it gives are not seen.

`getName()`, `toString()` and `setName()` are no events: a strategy does not explore the two orders of a `setName()` and another use
of the same name. The report of a check names two limits (`getLimits()`, and a warning in the log):

- the program has read a name that was generated;
- one task has set a name that another task uses. This is not reported if the task that has created the thread names it
  and then starts it, and after that only this task and the thread itself read the name.

As in the JDK, `toString()` of a thread leaves out the thread group once the thread has ended. If the thread is not
joined before, the text can differ when an execution is repeated, and the report does not say so.

`Thread.currentThread()` in instrumented code gives a task the same object during its whole life, also in main, in a
thread of a pool and in a process of the message-passing API. Code that is not instrumented, and the code of an enum,
gets the JVM's own thread instead, which can be another object with another `getId()`. A program that compares the two
can be reported wrongly, or pass although it fails.

## Collections

JMC replaces three collections of `java.util.concurrent`, and `Vector` and `Stack` of `java.util`, so that the strategy
sees their accesses:

| Class | Modelled as | Refused |
|---|---|---|
| `CopyOnWriteArrayList` | one read event for a call that reads, and events for the position of an iterator or a spliterator; a critical section for a call that modifies | `subList`, `reversed` |
| `ConcurrentSkipListMap` | the same for each entry; an iterator or a bulk call reads the map once for each step | submaps, descending views, `clone` |
| `ConcurrentHashMap`, `newKeySet` | as above; `compute`, `computeIfAbsent`, `computeIfPresent` and `merge` run their function in the critical section | bulk calls with a parallelism threshold, a modification of the map by such a function |
| `Vector`, `Stack` | a critical section of the object's monitor for a call that is synchronized in the JDK, also if it only reads; a bulk call writes element by element; a read event for `hasNext()` of an iterator and `hasMoreElements()`, and for each element that a stream reads; read and write events for the positions of iterators, enumerations and spliterators | `subList`, `reversed`, access of a subclass to the protected fields, `stream()` and `spliterator()` under `jmt` |

All of them refuse parallel streams (`parallelStream()`, `stream().parallel()`), `trySplit()` of a spliterator and
serialization. The strategy `jmt` does not support `ConcurrentSkipListMap`, and of `ConcurrentHashMap` only `new` without a
map to copy, `get`, `put`, `putIfAbsent`, `containsKey` and `getOrDefault`, on a map that the execution itself has made. Its
keys have to be strings, boxed values, enum constants or classes there; any other key (a record, a `UUID`, a list) only
if main has put it into the map before it made the first thread. A refused call ends the check with "not supported" and
the name of the call. Other classes of `java.util.concurrent` with shared state, such as `ConcurrentLinkedQueue`, are
refused where they are created. A collection of these classes that a library has made is refused where the program uses
it through a type of `java.util.concurrent`, or as a `Vector` or `Stack`.

The report names the limits of the calls that the program has used. For both maps `size()` is exact, while the JDK's can
miss unfinished modifications, and an iterator takes a value and finds the next entry in one step. If several threads
share an iterator, an enumeration or a spliterator of a map, not every result that Java allows there is explored. For
`ConcurrentHashMap`:

- the entries come in the order in which their keys were first added, not in the order of the hash codes;
- while a function runs, every other modification of the map waits; in the JDK only some with a key in the same bin do,
  so a deadlock that JMC finds there may not exist in the JDK;
- a stream that is made before the map has had an entry sees later entries, and `estimateSize()` of a spliterator is
  `Long.MAX_VALUE`.

For `Vector` and `Stack`:

- `getClass()` gives the class of the replacement;
- `addAll(c)` counts its modification before it takes the monitor, as in the JDK;
- `sort` writes the elements that change from the first to the last. While it runs, a stream of the same vector can see
  other intermediate states than in Java. If the comparator throws an exception, the elements stay in their order, while
  the JDK can leave them partly sorted. The report names both limits when they apply;
- `Collections.synchronizedList(vector)` is refused in a check, as for the other collections;
- a library that is not instrumented and synchronizes on a vector of the program takes another lock than the calls of
  the vector, so JMC does not see that they exclude each other.

## Calls that JMC does not see

The agent rewrites the calls in the classes that it instruments. It does not see, and does not refuse:

- calls by reflection or method handles, except those listed under "Fields reached without a field instruction";
- calls in enums, in classes with a `finalize()` method, in classes marked `@JmcIgnoreInstrumentation` and in
  libraries outside the instrumented packages;
- calls through an interface that does not belong to `java.util.concurrent`: `getName()` of a thread through an
  interface of the program gives the name without a note in the report, and a `ConcurrentHashMap` that a library has made
  and that the program holds as a `java.util.Map` runs the JDK's code.

If a method of a class with a finalizer (`protected void finalize()`) runs in a check, the result says so: "the code of
the class ... is not tracked, because it has a finalizer". A race or a lock in such a class is not seen. It is a limit under
every strategy. The result is also "incomplete" under `trust`, and with `readValues=true` under every strategy that
explores all executions, such as `jmt`. Remove the finalizer for the test.

The same holds for an enum with a method that reads or writes a field of another class directly, as in
`enum Op { INC; void apply(Cell c) { c.x++; } }`: "the code of the enum ... reads or writes fields of other classes, which
JMC does not see". If no other thread uses these fields at the same time, no race is missed. Let the enum call a method of
the class instead, such as `c.increment()`; its accesses are seen. Do not call it from a `synchronized` method or block of
the enum: JMC does not know that lock, and the check can hang. What a constructor or the static initialiser of an enum does
directly to fields of other classes is not named, nor is a constructor of an enum that gives its object to other code
before it ends. With `readValues=true`, `jmt` and `must` do not give the value that a
method of such an enum, or of a class with a finalizer, writes to a field that the program has used before: a later read
gets the older value, so the check can fail for a correct program or pass for a wrong one.

What a library does with threads of its own is described under "Threads that JMC does not control".

## What a result assumes

Four uses of the JDK make the result itself weaker, so the result states them. If the program uses one of them and the
check finds no failure, the log says "completed, assuming ..." with the assumption, and
`JmcModelCheckerReport.getAssumption()` returns it; a JUnit test still passes:

- numbers from `ThreadLocalRandom`: each thread or pool task gets one fixed sequence;
- `UUID.randomUUID()` under a strategy that repeats executions: the values of random UUIDs do not matter;
- under such a strategy, random numbers without a seed in a static initializer that code before the check has run, also
  if the program does not use the class: it does not use the numbers;
- under `jmt`, lookups and `putIfAbsent` of a `ConcurrentHashMap` after the program has made a thread: each call is one
  action in the order Java gives the volatile accesses and the locks.

A check that is incomplete, or that ends at its time limit, states the assumption too. A failure is reported without it.
When `must` splits a check over several JVMs, the launcher prints the limits of all of them; the assumptions of the workers
are not stated.

Every result of `must` and `mp-state` also states what these strategies take for granted, whatever the program does:
that processes share nothing outside the message-passing API. By default this is not checked, so a program that breaks it
can pass although it has a failure. `must` with `readValues=true` or with its ownership check looks at the fields of
instrumented classes, and its sentence says what it leaves out. See `getPremise()` in the report and
[the restrictions](must-api.md#the-mp-state-strategy). A cutoff run
states it in its own list of premises instead, as (O-iso).

A result without an assumption can still have limits, for example on the `size()` of a map under `trust`. The limits
that JMC notes are in `JmcModelCheckerReport.getLimits()`, and the log warns of each.

## Obligations and cutoff runs

`ObligationRunner` checks a program of state machines step by step from templates. A cutoff run explores a program with
`must` and stops a process when its declared states repeat. It is a prototype that only JMC's own code can start today.
Both answers hold only under premises.

- **What SAFE assumes.** The result line of a cutoff run with the verdict SAFE ends with "assuming" and the labels of the
  premises, such as (A-det) and (O-D). The text of each premise is printed directly above the line.
- **A process must be a function of its arguments**, that is, of its state and the answers that it gets. JMC does not
  detect every program that breaks this. For example, a process may not read a static field that is not final. In a
  class that the agent rewrites, JMC sees the read and refuses the run, except with
  `instrumentationLevel=sync_points_only`. In a class that the agent does not rewrite, and in a run without the agent,
  it does not see it, and "PROVED" or SAFE can be wrong.
- **No static initialiser calls the message-passing API, and no static state takes anything from one execution to the
  next.** The JVM runs a static initialiser only once, but JMC runs many executions in one JVM. Without the agent JMC
  does not check this: SAFE, UNSAFE and the answer of the check of the declarations can be wrong for a program that does
  either, and the answers of an obligation for a program whose static state takes something along. With the agent, the
  answers of an obligation can still be wrong if the classes that hold or change this state are not instrumented.
- **With or without the agent.** `ObligationRunner` runs both ways. A cutoff run gives SAFE or UNSAFE only without the
  agent; with it the answer is UNKNOWN(ISOLATION_RUN) instead. "PROVED" does not say whether the agent was there, and SAFE
  does not say that it was absent.
- **A message that can name the wrong cause.** After an obligation that JMC has refused, the next ones of the same
  report, and later runs in the same JVM, can be UNSUPPORTED with "the static initialiser of K may have failed earlier
  in this JVM, which then never runs it again; use a new JVM". JMC says so for every class of the program that has a
  static initialiser and was not yet initialised then. The class K may be untouched and correct. Look at the first
  refusal in the report, and at the end of the message after "What happened"; then run the program in a new JVM.
- **The time limits of a cutoff run** hold for a phase: 30 s for the set-up, 60 s for each iteration and 10 s for the
  tear-down, by default. The last search for further work, which finds none, counts as an iteration. By default nothing
  limits the whole run: one with k iterations can take about k times the limit of an iteration. `withTotal` sets a limit for
  the whole run. When a limit passes, the answer is UNKNOWN(TIME). JMC promises an end after a phase stops making progress,
  not a length of the run.
- **A nearly full heap.** If JMC stops the check because the heap is nearly full, an obligation answers INTERNAL_ERROR
  with "exhausted=false" and a cutoff run answers UNKNOWN(INCOMPLETE) with a text that begins "missing: exhausted".
  Neither names the heap; the warning "The heap is nearly full" in JMC's log does. Give the JVM more memory (`-Xmx`).
- **One cutoff run in a JVM.** A second one is refused, also after the first has ended, and so is one after another
  check. If two threads start one at once, only one runs, and it can answer UNKNOWN because of the other's attempt.
  Start each in a JVM of its own.
- **Start a new JVM after each build.** `ObligationRunner` reads the class files of the program to see what its code can
  call, but it runs the classes that the JVM has loaded. If a class file is replaced after its class was loaded, for
  example by a build, the two can differ. JMC does not always notice this, and "PROVED" can then be wrong for the code
  that ran. A cutoff run does not scan class files.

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
- A check that would pass looks once more for threads that JMC does not control. If one can still go on, whoever started
  it and also if it is older than the check, the check ends with "not supported: a thread that JMC does not control still
  runs at the end of the check" and names the thread. JMC waits up to 1 second for such threads to end. A thread that
  waits without a time limit and an idle worker of a pool are no reason, because only another thread can make them go
  on; the wait for the end of a process or for a `ReferenceQueue`, and that of a virtual thread for a socket, are one.
  So is, on Java 21, a virtual thread that waits in `Object.wait` or inside `synchronized`. Threads of the JVM and of
  the test engine (JUnit, Gradle, Maven, IntelliJ) are left out.
  A process that Java code has started, or for whose end it waits, counts while it lives, because of what follows its end; so do a finalizer
  that runs, and code in JUnit's `assertTimeoutPreemptively` that goes on after its time limit.
  To avoid the refusal, end the thread in the program or before the check: cancel the timer, close the client or the
  server, shut the pool down, or join the thread. This also concerns the threads that a library keeps, such as the
  selector of an HTTP client or the housekeeping of a connection pool. Do not run tests that start threads beside a
  check in the same JVM: a check in which threads are started all the time is refused too.
  If a thread of yours waits for a check on another thread, let it wait without a time limit.
- A library can have a thread that cannot be ended, such as the one of Guava's `FinalizableReferenceQueue`. If you know
  that it has nothing to do with the program, name it in the system property `jmc.threads.vouched`, for example
  `-Djmc.threads.vouched=com.google.common.base.internal.Finalizer,pool-housekeeper*`: names of threads, separated by
  commas; `*` at the end stands for any rest. JMC does not check this. The result then says "a thread that JMC does not control could still run at the end
  of the check", with the class, the name and the code of each such thread that was there, as a limit. A virtual thread
  has to be named itself, not the worker that carries it. `process reaper*` stands for every process that Java code has
  started or waits for, and `RMI *,JMX *` for the threads of a JMX connection to the JVM. With `--split` the property has no effect in the worker JVMs:
  such a thread there is refused.
- **Not seen:** a finalizer or the action of a `Cleaner` that a library has registered and that has not begun yet when the
  check ends: the JVM does not tell of them, and the check says "completed". Elsewhere than on Linux with HotSpot also a
  thread that was woken at the end of the check and that the operating system does not run for 20 ms. And a thread that
  does nothing that is an event. Under `random` and
  `pct`, for example, accesses to array elements are no events by default.

## Fields reached without a field instruction

Instrumented code can read and write a field without naming it. JMC treats the ways differently:

- `java.lang.reflect.Field`: `get`, `set` and their typed forms are events, as a direct access to the field is. A write to
  a final field of an object is refused, because reads of final fields are no events. A write to a static final field, for
  which Java throws an exception, can succeed in instrumented classes and is not refused.
- `VarHandle`, `Unsafe` and the `get` and `set` methods of `java.lang.reflect.Array` are refused ("not supported"). Calls that
  touch no shared memory, such as fences, look-ups, offsets and `allocateInstance`, are allowed. This holds under every
  strategy, also for array elements under `random` and `pct`, where a direct access is no event.
- `MethodHandle`: `invoke`, `invokeExact` and `invokeWithArguments` are allowed for a direct handle to a method or a
  constructor, except to the methods named above that reach a field. Every other handle is refused, also a bound or
  combined one, because JMC cannot tell what it does.
- **Not seen:** the calls above made by `Method.invoke`; a handle that a library invokes; other methods of the JDK that the
  program calls through a handle, such as `System.arraycopy`, which are modelled when called directly; and what classes do that are not
  instrumented, among them enums and classes with a finalizer.
- A lazy val of Scala 3 is expected to be refused in instrumented classes, because its code uses `Unsafe` or a `VarHandle`,
  depending on the version of the compiler. This is not tested.
- With `instrumentationLevel=sync_points_only` field accesses are no events, those by `Field` neither.

## A check that ends at its bound on iterations

If the bound (`numIterations`) ends a check under `trust`, `must`, `jmt` or `mp-state` while executions are left to
explore, the result is "incomplete", with the reason `the bound of 100 iterations ended the exploration`; a JUnit test still passes. If the bound
is the number of executions that the program needs, the check is complete. For `jmt` and `jmt-blocked` the bound counts
runs, not executions; for `jmt-well-behaved` the two numbers are the same. `random`, `pct` and `fair-pct` never explore
every execution and do not say so, nor do the estimators. If one of the other limits of `mp-state` was reached (its time limit, the length of a path, the number of states, the
steps of the processes between two decisions), the check is "incomplete" as well, with the reason
`mp-state reached a limit of its own` and the list of these limits. If the heap was nearly full, the search is stopped
and the reason is `mp-state ended its search because the heap was nearly full; give the JVM more memory (-Xmx) or bound
the search`. For every other strategy the checker itself looks at the heap between two executions: if at least 90 % of
its greatest size is in use, and still at least 80 % after a collection, the check ends there without a failure, as
"incomplete" with the reason `the check ended early because the heap was nearly full; give the JVM more memory (-Xmx)
or bound the check: after K executions` (`after K of N executions` with a bound). A check that ran until the JVM failed
with `OutOfMemoryError` before, or became slower and slower, now ends in this way. `-Djmc.maxHeapPercent=P` sets the
first number (the second is 10 points lower), 0 turns the check off; `mp-state` has its own property,
`-Djmc.mpstate.maxHeapPercent`. One execution that fills the heap alone is not stopped, and in a JVM that does not
collect on request (`-XX:+DisableExplicitGC`) garbage counts as in use. The workers of a split check (`--split`) turn
this check off: each is a JVM of its own and reports a full heap as a failure of its item.

A check under `jmt` or `jmt-blocked` is "incomplete" as well if a read that was to take a value written by another thread
had to wait until that thread had written the object to the field, with the reason `the strategy jmt made a read wait for an object
that the run had not yet written, so executions may be missing`: the strategy does not run the executions in which the
waiting thread goes on before the writing thread has reached the write.

A check under `jmt` or `jmt-blocked` is also incomplete if a constructor writes a final field and can then give its
object to other code before it ends. Another thread that reads the object in a data race is never shown the default
value of that field. The check may name a constructor whose object reaches no other thread; nothing is lost then.

A check under `jmt`, `jmt-blocked` or `jmt-well-behaved` ends with "not supported: accesses to shared memory,
new threads or other events in the static initializer of ..." when the static initialiser of an enum, of
an interface or of a class that is not instrumented, such as one of a library, calls instrumented code or makes a
thread inside the check: the JVM runs such an initialiser only once, so only one execution has its events. A failure of the program that the
same execution shows for certain is reported instead.

Under `jmt` and `jmt-blocked` these cases are known and are not noticed: a check can end as completed although
executions are missing, and in the first case it can also report a failure that no execution has.

- Objects are told apart by the order in which they are first accessed. If threads access two objects of a class first,
  in an order that depends on a value read in a data race, one object can be taken for the other. If you can, access
  every shared object in the main thread before the first thread starts.
- A thread makes more or fewer accesses to one location before an access that two executions share, as in
  `if (r == 1) z = 1; z = 2;`.
- A thread constructs another thread only under a condition, as in `if (r == 0) new Thread(..);`, before it constructs
  a further thread.
- Whether a `compareAndExchange`, a `compareAndSet` or a `putIfAbsent` of a `ConcurrentHashMap` succeeds depends on a value
  read in a data race, and that value depends in turn on what the thread writes after the call. An example is
  `r = p; if (x.compareAndExchange(r, 5) == 1) q = 1;` while another thread runs `p = q;` and a third one `x.set(1);`
  (`p` and `q` are plain fields, `x` is an `AtomicInteger`, all 0 at the start). With `putIfAbsent` it was seen
  when the thread reads the same key again after the call, with `compareAndSet` also without such a read.

`jmt` does not model the guarantees of Java for final fields (JLS 17.5): it can report a failure in which a thread that
got an object in a data race reads the default value of something reached through a final field of that object,
although Java excludes that.

## A program that ends the check itself

If main throws `HaltCheckerException.ok()` or `HaltCheckerException.timeout()`, the check ends at once and its result is
"incomplete", with the reason `the program ended the check with HaltCheckerException`: the execution under way is not
judged, and other executions are missing. A failure found before is still reported. In another thread these exceptions end
that thread only. Two limits:

- With the strategy `jmt`, a failure, in this execution or an earlier one, is reported only if it is already certain that
  Java has such an execution. Otherwise it is dropped with a warning in the log.
- A strategy can stop an execution early. If main throws one of the two exceptions from a `finally` block then, the whole
  check ends as incomplete too, although the strategy would have gone on with other executions.

## Array elements

Under `trust` and the estimators, every access to an array element in instrumented code is an event, as an access to a
field is. It adds executions only where threads share elements. The option `arrayElements=false` switches the events off.

If a check with such a strategy finds no failure but has not seen all accesses, its result is "incomplete", with a reason
such as `array elements not tracked in java.nio.ByteBuffer.wrap`: executions can be missing. The log says so, and
`JmcModelCheckerReport.getIncomplete()` returns the reason; a JUnit test still passes. The reasons are:

- The events are switched off, or `instrumentationLevel` is `sync_points_only`. The strategies `jmt`, `jmt-blocked`
  and `jmt-well-behaved` do not run at that level: the check ends with "not supported", since they need the events of
  fields.
- A library got an array of the program (as an array; for `Object` see below): what it does with the elements is not
  seen. An array made for the call alone, as for `String.format("%s", x)`, does not count. If the call came in a static
  initializer or before the check, all later checks of the JVM say so. Copy the elements in a loop instead, or let the
  agent instrument the library.
- An enum or a class with a finalizer uses an array: the agent makes no events in such classes.
- A method is too large for the added code.

JMC knows what these methods do with the elements, so they are no such reason: `clone` of an array, `System.arraycopy`,
`toArray(T[])` of a collection (for a class of your own see the end of this section), `getChars`, `String.valueOf(char[])`,
a string made of a whole `char[]` or `byte[]`, and `fill`, `setAll`, `sort`, `copyOf`, `copyOfRange`, `equals`, `hashCode` and `toString` of `java.util.Arrays`. Java does not
say in which order they use the elements. A check explores one order: from the first to the last, where `arraycopy` writes
each element before it reads the next, and `sort` reads all before it writes. What another order would show is not found.

Not noticed, so the check says "completed": an array that a library returns and still uses, such as `ByteBuffer.array()`,
an array that a library gets inside another object, and an array that is passed as `Object`, except to the methods that are known to use it, such as `Array.get`, and to
Scala's library, which gets generic arrays in this way. (`Option`, tuples and functions only pass it on and do not count.)

`pestor`, `fj-pestor` and `abs-dag-estimation` end the check with "Reading from an empty coKey" at a read of a field or an
array element that nothing has written before, such as `a[0]++` on a new array. Let the program write the first value itself.
They refuse a program that takes a lock, because the estimate would be wrong. Monitors, updates of atomic variables and
changes of concurrent collections take one.

`random`, `pct` and `fair-pct` have no events for array elements: they do not switch threads there. A race on an element is
found only if another event, such as the read of a field, lies between the load and the store. If an execution
shows two threads that use the same element with nothing between them that puts them in order, and one of them writes it,
the result names this as a limit (`JmcModelCheckerReport.getLimits()`): the program has a race on an element, and the check
does not show all that can come of it. An array that is used under a lock, or that main fills before it starts the threads
or reads after `join`, gives no limit. A second
limit names code in which JMC does not see all accesses: an enum that calls a method such as `System.arraycopy`, `clone` or
`Arrays.fill` with an array, an enum that shares an element with another thread (JMC sees no lock in the code of an enum),
and a method that is too large for the added code. A class with a finalizer has a limit of its own. Nothing is said about
an array that a library uses, for example in `InputStream.read`, about an enum with `readValues=true`, or with the
instrumentation level `sync_points_only`; and of one array only the last 256 separate ranges of accesses are compared. Two threads
whose order comes only from `Thread.isAlive()`, from `getState()`, or from a lock that is taken in code that JMC does not
see get the limit although they do not race. `pct` switches threads at a few places only, so it needs more executions to show
the race. The search compares each access with at most these 256 ranges, so it takes about a microsecond for each access, whatever
the size of the array; a program that does little else can take several times as long.

To look for such races, use `trust`, or the agent option `readValues=true` (it cannot be set in the `jmc` block). The option
gives `random` more places to switch threads, so it can need many more executions to find other bugs; `pct` suffers less.

Where accesses to array elements are events (under `trust`, `jmt` and the estimators, with `readValues=true` under
every strategy, and when coverage is measured), JMC does not hand your array to `toArray(T[])` of a collection class
of your own if the call goes through a type of the JDK, such as `Collection` or `List`. It calls the method with an
empty array and copies the result into the array of the caller, if it fits. If the method does not follow the contract
of `Collection.toArray`, the program sees another result than in Java, without a message. The same happens if a
collection of the JDK wraps yours, such as `Collections.unmodifiableCollection`. The repair is planned for
11 January 2027.

## Programs that do not repeat an execution

`trust` runs an execution again to reach a point where it can go on differently, so what a program does may depend only
on the order of its threads. If the part that is run again does something else than before, the check ends with "it did
not repeat an execution" and names the first difference. This says nothing about the program's correctness. Usual causes:

- a static field that keeps its value from an earlier execution, for example a cache or a counter;
- a static initialiser: the execution that uses a class first in the JVM runs it at that point, later ones at their
  start. The table that `javac` adds for a `switch` over an enum is not such a class: JMC leaves it filled once;
- the clock, and random numbers that a library draws.

The second cause concerns correct programs too: one is refused if it uses a class with a static initialiser for the
first time after another recorded step, such as a write of a field that threads can share, making a lock, or the use of
another such class:

```java
Config.size = 5;            // a write of a static field
int x = Table.first;        // the first use of Table, which has a static initialiser
```

Such a first use can also make the check hang, without a message: `trust` can give the turn to another thread while
one thread is inside the static initialiser of a class. If that other thread uses the same class, it waits in the JVM
for the initialiser, where JMC does not see it, and the check never ends. With the option `jmcManagedStatics=on`,
described below, the check ends with "not supported" instead, except for a class outside the instrumented packages.

There are two remedies:

- Have such classes initialised before the check starts, for example with `Class.forName("com.example.Table")` in a static
  initialiser of the test class. Every execution then runs their initialisers at its start.
- Give the agent the option `jmcManagedStatics=on`, for example
  `-javaagent:jmc-agent.jar=instrumentingPackages=com.example,jmcManagedStatics=on,jmcRuntimeJarPath=jmc.jar`. Every
  execution then initialises such a class at its first use. The option is new: it works with `trust`, `random`, `pct`
  and `fair-pct`; with the Gradle plugin, set `managedStatics = true` in the `jmc` block. The released agent 0.3.0,
  the plugin's default, ignores the option without a message: set `version` to a later one. With the option, an
  ordinary test that is not a check cannot use an instrumented class with a static initializer before an execution has
  initialised it; the use ends with "not supported". Much of what it cannot handle ends with "not supported", for
  example an interface with a field that is not a constant, or under `trust` a class that is first used after a thread
  was started and then used by a second thread, main included. The static fields of an enum, and of a class that is
  not instrumented, keep their values from one execution to the next; a check that uses one of an enum that can change
  ends with "not supported" (see the paragraph on enums). A check also ends with "not supported" once a class outside
  the instrumented packages has been loaded that reads or writes a static field of a class inside them: that access
  would not initialise the class. The message names the class; have it instrumented too. The same holds once a class
  outside the instrumented packages has been loaded that extends a class inside them with a static initialiser or a
  static field that is no constant, whether or not the program uses it: its code could run before that superclass is
  initialised, or without initialising it. A superclass inside the packages whose class file cannot be read counts.
  This also ends checks of correct programs, mainly of three kinds, because the agent cannot tell them from the wrong
  ones. With `com.example.Base` instrumented and holding a static counter, and `lib.Plugin extends Base` not
  instrumented: a program that only loads `lib.Plugin`, for example by `Plugin.class.getName()`, and never uses it; a
  program in which instrumented code always makes the first use, `new Plugin()` in your own class; and a program in
  which the library itself runs `new Plugin()` where `Plugin` has no static state and its constructor does nothing
  before it calls `super()`. In all three, have `lib.Plugin` instrumented too. The JVM does not show the
  agent a class that is loaded while another class is being loaded. Such a class ends the check as well if it is
  inside the instrumented packages, or if it is outside them and a class loader of the program defines it or it has no
  class file; the message says so, and loading the class before the check starts avoids it, unless the program makes a
  new class loader in every execution. One on the class path is read then and refused only for such an access or such a superclass; classes
  that Java generates for reflection, proxies and lambdas are left out. Not noticed, and then the value can be
  wrong without a message: a use by reflection, by a method or variable handle or by `Class.forName` from a class
  outside the packages; `new Base(argument)` in a class outside the packages, where the argument reads what the
  initialiser of `Base` writes; a read or write, from outside the packages, of a static field of a class inside them
  that has a finalizer or is marked `@JmcIgnoreInstrumentation` and extends a class whose initialiser JMC runs; a
  hidden class that extends a class inside them; an access from a class of the packages `org.apache.logging.log4j` or
  `org.objectweb.asm` that the agent was not shown; and, if no packages are named, a class inside the default scope
  that was loaded without being shown to the agent.

Avoid two classes of one name from different class loaders in one JVM, for example a test that loads the program with
a loader of its own while another copy is on the class path. Without `jmcManagedStatics=on`, JMC gives the static
fields of only one of them their first values again at the start of an execution; the other keeps the values of the
execution before. Under `jmt`, the two also count as one class: a read of a static field can return a value of the
other one. There is usually no message, and a check can report a failure that Java does not have, or miss one. The
repair is planned for 6 January 2027.

Until JMC handles the first use of a class in every case, prefer the first remedy. Under `jmt` it helps for a class that
is not instrumented; an instrumented one can be refused with and without it. Put the call into a static initialiser of
the test class (with the launcher, of the program class): JMC does not run `@BeforeAll` methods for its own tests. The
initialiser of an instrumented class then runs at the start of every execution, in the main thread and before the test
method. The check sees its steps there, but says nothing about a first use at a later point, nor about threads that use
the class for the first time at the same moment. The initialiser of an enum, or of a class that is not instrumented,
runs once, before the check, and the check says nothing about what it does. An initialiser that creates or starts a
thread, or gives a task to a pool, cannot run before the check.

If two threads are the first to use a class with a static initialiser, `trust` does not explore which of them comes
first: the check can hang, end with "not supported", or end as completed after a part of the executions. A repair in
which `trust` with `jmcManagedStatics=on` explores which thread initialises the class while the others wait has no
date yet. On 6 January 2027, `trust` is to end such a check with "not supported" instead of hanging, also for an enum
or a class that is not instrumented, except in a few cases, for example if the waiting thread is a virtual one. On 11
January 2027, `jmt` with the option is to run an initialiser again in every execution, in the thread that first uses
the class, if no other started thread is unfinished at that point; otherwise the check ends with "not supported". The
two repairs that run an initialiser in every execution do not cover the initialiser of an enum, of an interface or of
a class that is not instrumented. If such an initialiser has steps inside the check, `jmt` ends with "not supported".
So does `trust` with `jmcManagedStatics=on`, except for a class outside the instrumented packages; for such a class,
and without the option, it can hang or end with "did not repeat an execution". Under `random`, `pct` and `fair-pct`,
with and without the option, only the execution that uses the class first has these steps; without the option, later
executions have those of an instrumented interface at their start. With the option, the check ends with "not
supported" if such an initialiser inside the packages uses a class that JMC initialises in every execution.

If two threads are the first to use an enum, or a class outside the instrumented packages, `trust` can run only the
execution in which one of them initialises it, and end as completed. This holds with and without the option, and also
if the initialiser has no steps; with the option, `trust` refuses an enum inside the instrumented packages whose
initialiser has steps. It changes the result only if what the initialiser computes depends on the thread that runs it
or on what other threads have done before; an enum with plain constants is not concerned. If the initialiser of a class
outside the packages starts a thread, `random` and `pct` can hang too. If the class is loaded before the check, neither
happens, but the check then says nothing about which thread initialises it.

With the agent, a check under `must`, `mp-random` or `mp-state` can pass wrongly if the static initialiser of an enum
or an interface leaves work for later, such as a task in a queue, or, under `mp-random`, if that of an enum starts a
thread or a pool that calls the message-passing API: the work is there only in the first execution.

Two more uses of static initialisers end a check with "not supported":

- with or without the option, the use by instrumented code of a field of an interface that is not a constant, such
  as `Duration LIMIT = Duration.ofSeconds(2)`: the JVM sets such a field once and JMC cannot set it again in every
  execution. Declare the field in a class.
- without the option, the static initialiser of an instrumented class that ends with an exception, or that JMC ends
  with its thread. JMC does so if the thread was already in the initialiser when its execution ended, or if the
  initialiser began later and does what JMC cannot let it do without an execution, such as starting a thread.
  The JVM never runs it again, so the check is refused from its next execution on, and so is a later
  check in the same JVM that uses a static field of a class of which the initialiser had written a field or read one
  that holds an object other than a `String` or a boxed value. A use of the failed class itself still ends with the
  `NoClassDefFoundError` of the JVM in two cases: in the execution in which another thread made the initialiser
  fail, and in a later check. Not covered: the initialiser of an enum, of an interface or of a class that is not
  instrumented, what the initialiser changed through such a class, a thread that JMC ends just after its initialiser
  has returned, and both refusals under `instrumentationLevel=sync_points_only`. With the option, the initialiser of a class
  runs again at the first use in every execution and its exception is the program's, as in Java.

Under `jmt`, `jmt-blocked` and `jmt-well-behaved`, a check ends with "not supported" ("cannot tell the initial value of
the field ...") when an execution reads or writes a field or an element of an object that is not created again in every
execution, such as one that the test creates before the check, after an earlier execution has written any field or
element of it: create the object inside the test method, so that every execution has its own. A counter that the test
keeps over all executions on purpose belongs, with the code that changes it, in a class with
`@JmcIgnoreInstrumentation`.
Not noticed: a change or a read that JMC is not told of, such as one of a collection of the Java library (`ArrayList`,
`HashMap`), an element set in a `Vector` or `Stack` or a read of one (`get`, `size`), or an access in code that is
not instrumented; the execution then goes on from the changed object.

An enum constant is one object for the whole JVM: it is not created again in every execution, and its fields are not
set again. A check ends with "not supported" when instrumented code, or the enum itself, reads or writes a field of a
constant that can change: a field that is not final, or a final one that holds an object that can change. An object of
these kinds cannot: a `String`, an `Integer` or the like, an enum constant, a `Class`, an object of exactly the class
`BigDecimal`, `Duration` or another such class of the JDK, a lambda that uses no variable from around it, and a list,
set or map made by `List.of`, `Set.of` or `Map.of` that holds only such objects. An array, a collection that can be
changed and an object of a class of the program that has fields are taken as state, also if the program only reads
them. A final field declared with a type of `java.util.concurrent` (other than `Callable` and `TimeUnit`), `Thread`,
`ThreadLocal`, `Vector` or `Stack` is refused by that type, whatever it holds. The message names the enum and the
field. Keep such state in an object that the program makes in every execution. What the static initialiser of an enum
does to constants in its own thread, also through the methods it calls, is not refused. This is about the state of
constants only: if the initialiser calls instrumented code that has steps, `jmt`, and `trust` with
`jmcManagedStatics=on`, end the check with "not supported". The initialiser runs once in the JVM, where Java runs it
once in every run of the program: a value that the initialiser computes from something an execution can change, such
as a static field of another class, stays as the first execution computed it, and nothing tells you; only with
`jmcManagedStatics`, and only if the value comes from a static field of an instrumented class that JMC initialises,
the check ends as not supported. What another thread does in that time is refused. An object of a class of the program
without fields, such as the companion object of a Kotlin enum, and a logger are no state; a logger of your own that
keeps what it is given is taken as none all the same. An object of an anonymous class that is made in the initialiser
of a field of a constant can have a field for its constant and is then state. An access through
`java.lang.reflect.Field` counts as a direct one, and there an enum outside the instrumented packages counts too; but
not with `instrumentationLevel=sync_points_only`, and not from a method of an enum or of a class with a finalizer. Not
noticed: an access through a field updater, one in a class that is not instrumented or is marked
`@JmcIgnoreInstrumentation`, a field of an enum outside the instrumented packages, and state that a constant keeps
elsewhere, for example in a static field of another class that JMC does not set again; there the next execution reads
what the last one wrote. A static field of an enum is judged like a field of a constant, with or without
`jmcManagedStatics`, since the static initialiser of an enum runs once: one that is not final, or a final one that
holds an object that can change, such as a map from names to constants or an array of the constants, ends the check as
not supported when it is used. Keep such a table in a class beside the enum.

Not everything is noticed: a difference in values alone, as long as the program reads, writes and locks the same, and a
difference after the part that is run again.

A correct program is refused too, with "not supported", if a part that is run again contains an operation that `trust`
does not record: an access through `null` whose exception the program catches.

## Random numbers

A `JmcRandom` gets its numbers from the strategy under `random`, `pct`, `fair-pct`, `mp-random` and the estimators built
on `random`. They try some values, not all. A seed given to `JmcRandom` is ignored. The seed of a check that you have
stored with an earlier version of JMC can lead to a different execution with this one; for which kinds of programs, see
"Replay" in the README. The strategies `trust`, `must`, `jmt`
and `mp-state`, and those built on them, do not give any numbers: the check ends with an error that names the event
`REACTIVE_EVENT_RANDOM_VALUE`. Under `must`, use `Nondet`: every choice is explored.

`ThreadLocalRandom` gives each task the same numbers in every execution, and the report of the check says that behaviour
that needs other numbers is not covered. In an enum, in a class with a finalizer and in a library it is Java's own.

Random numbers of Java itself are chosen by no strategy:

- With a fixed seed, as in `new Random(5)`, the numbers are the same in every execution, if each execution makes the
  generator. The check covers these numbers only.
- Without one, as with `new Random()`, `Math.random()`, `Collections.shuffle(list)`, `new SplittableRandom()` or any
  `SecureRandom`, they differ in each execution. `trust`, `must`, `jmt` and `mp-state`, and those built on them, repeat
  executions and end the check with "not supported" and the name of the call, also if `setSeed` follows. Under the other
  strategies a check tries the numbers that happen to come, and a failure that depends on them may not come again.
  If an earlier test in the JVM has used a class whose static initializer makes the call, JMC runs that initializer
  again in each execution, whether the program uses the class or not. A check that JMC sees using it, or a class whose
  static fields the initializer writes or takes objects from, ends as above; any other result states the assumption that
  the program does not use what the initializer has made.
- `UUID.randomUUID()` is allowed. Under the strategies that repeat executions the result states the assumption that the
  values of random UUIDs do not matter (see "What a result assumes").

**Not noticed:** random numbers that a library draws from a generator of its own, such as Kotlin's `Random`; a seed that
differs in each execution, such as `new Random(System.nanoTime())`; `System.identityHashCode` and the hash code of an object
whose class does not define one; and a generator that lives on from one execution to the next, for example in an enum.

## Objects of the JDK that threads share

A call to a JDK object that JMC does not replace is no event, for example `add` of an `ArrayList`, `put` of a
`HashMap` or a `Hashtable`, `append` of a `StringBuffer`, `nextInt` of a `Random`, or `System.setProperty`. JMC does not
know that two such calls of different threads depend on each other:

- `trust`, the estimators built on it and `jmt` can miss executions. If two threads call `add` on one `ArrayList`, `trust` and
  `jmt` explore one order of the two calls and say "completed". `trust` explores both orders if the threads hold a common
  lock or `synchronized` around the calls. `must` and `mp-state` see no such call either; see "Memory" in
  [must-api.md](must-api.md).
- `random`, `pct` and `fair-pct` see the orders that come from their switches between threads at other events. Inside such a
  call they switch only if it runs code of the program, such as an `equals`. So no strategy finds an error that needs two
  threads inside such calls at the same time, such as an element that is lost when two threads call `add` on one
  `ArrayList`; the check passes, without a note. If the object has a monitor of its own, as a
  `Hashtable` has, the check can hang then.

So protect such an object with a lock that JMC models, or use a class that it replaces.

## Instrumented code outside a check

Only one check runs at a time in a JVM. A check whose caller has given it up can still run, for example after a time limit
of JUnit with `threadMode = SEPARATE_THREAD` or after `assertTimeoutPreemptively`. The next check then waits up to 10
seconds for it (`jmc.reset.threadWaitMillis`), and is refused with "not supported: a check while another one runs in this JVM" if it has not ended.
So are all later ones while it runs, which can be until the end of the JVM. The report of the check that still runs names
each such attempt as a limit, whether the other check then ran or was refused. The limit does not matter unless the program
of the running check has started the thread that tried. Give such tests a JVM of their own, or limit
the check itself (`timeout` of the configuration). A program that starts a check on one of its
threads that JMC controls fails its own check.

A test can call instrumented code before a check, between two checks and after the last one, for example to prepare
the input. That code runs as plain Java: its steps are no part of any execution, and no strategy chooses anything in
it. With `jmcManagedStatics=on`, such code cannot use a class with a static initialiser that no execution has
initialised yet: that use ends with "not supported". `Random` and `ThreadLocalRandom` give random numbers there. Locks
and `synchronized` exclude the threads of the test from each other, and the operations of the atomic classes are
atomic. A `ReentrantReadWriteLock` keeps two readers apart there too. Classes that JMC refuses as a whole in a check,
such as `Semaphore` or `LockSupport`, work too. A single method that JMC refuses on a class that it replaces, such as
`tryLock` of a read-write lock, throws an exception there as well.

Creating or starting an instrumented thread, giving a task to a thread pool, `Object.wait`, `Condition.await`, `join` and
`tryLock` with a time limit need the scheduler. Outside a check they throw `JmcUnsupportedFeatureException` ("not
supported outside a check").

No thread may hold a lock or a monitor that instrumented code has taken when a check starts: the check is refused then.
This section does not cover a thread of the test that runs instrumented code while a check runs.

**Static fields.** Every execution runs the static initializers again, but without `jmcManagedStatics` it does not
first set the fields back to their default values (see "Wrong values without a message" below). So what a set-up
before the check leaves in a static field does not carry over reliably: an initialiser that sets the field again
overwrites it, and an object that the set-up got from the field is then no longer the one in the field. If the class
has a static initialiser, or with `jmcManagedStatics=on`, the check ends with "not supported" and names the field if it
reads a static field that

- instrumented code outside a check has written, for example `Config.limit = 3` in a set-up, or
- such code has read, if the object can change: `Registry.LISTENERS.add(...)`, a static lock, atomic or array, or the
  state of a Kotlin or Scala `object`; then also every other static field of that class whose object can change.

Without the option, in a class that has no static initialiser, the value of the set-up stays in the field, and the
check does not say so.

Move such a set-up into the check. An assertion after an earlier check counts like a set-up for the next one. A field
passes if its object cannot change (a string, a number, an enum constant, an object with only such final fields, an
immutable collection of Scala other than `ArraySeq` and `LazyList`) or is a logger. The code of a static initializer
that runs again does not count.

Lost without a message: a set-up by code that JMC does not instrument, such as an enum or a test class that is not
instrumented, or by reflection (both are seen with `jmcManagedStatics=on`, reflection through `Field.get` and
`Field.set`); every such set-up with `instrumentationLevel=sync_points_only`; what the set-up changes in a logger, such as
its level or the messages that a logger of your own keeps; an object or a value that the initializer of one class puts
into a static field of another; and the identity of an object that cannot change, if a program compares it or locks it.

Wrong values without a message. Without `jmcManagedStatics`, four kinds of program get, from the second execution of
a check on, values that Java never gives:

- A static field that has no value in its declaration, as `static int count;`, keeps the value of the execution
  before, whether or not its class has a static initialiser, and so does one that a static initialiser changes without
  setting it first, as in `static { count++; }`. Code that reads a static field before the initialiser has set it gets
  the last value and not the default. A later check in the same JVM, for example the next `@JmcCheck` method of the
  test class, starts from the last value too. So a check can report a failure that Java excludes, or end as completed
  although the program fails.

  In Java source code, write `static int count = 0;` instead, if only the program inside the check reads the field.
  This does not help code that reads the field before its initialiser has set it. The class then has a static
  initialiser, so a check under `trust` can be refused or hang if the class is first used in the middle of an
  execution; see "Programs that do not repeat an execution".

  Do not collect results in a static field that the test reads after the check, such as a `violated` that an execution
  sets when something is wrong. Let the program fail inside the check, with an assertion or an exception. With an
  initial value, JMC sets the field back at the start of every execution; with `jmcManagedStatics=on` it does so at the
  first use of its class in an execution, also without an initial value. So what an earlier execution has set can be
  lost, and the test can pass although an execution set `violated`. JMC usually gives no message. A counter that you
  keep over all executions on purpose belongs in a class with `@JmcIgnoreInstrumentation`.

  A field without a value of its own keeps the last one under every strategy, with these differences. `trust` can also
  end with "did not repeat an execution". `mp-state` refuses a write to such a field if the class has no static initialiser. `jmt` ends with an
  error that names the field if an earlier execution of the same check has written it. Neither `mp-state` nor `jmt`
  gives a message for a value that an earlier check has left. In a run without the agent no initialiser runs again,
  and writing `= 0` does not help.
- The static initialiser of an enum writes a static field of another class, as in
  `enum Mode { A; static { Outer.x = 20; } }`. The initialiser of the enum runs once in the JVM, that of `Outer` in
  every execution, so later executions lack the write of the enum. Under `random`, `pct` and `trust`.
- A class that the agent leaves out has a static initialiser that sets a static field, uses an instrumented class
  whose initialiser reads that field, and sets the field again. Only the initialiser of the instrumented class runs
  again, and it reads the last value of the field, not the one the field had at that point. Under `random`, `pct` and
  `trust`.
- Two static fields refer to one object, and the initialisers of two classes change it, each through another field,
  for example by adding to one list. When JMC runs them again the changes can come in another order. `random` and
  `pct` then report the other order; `trust` gives no value and ends with "This is no result about the program".

With `jmcManagedStatics=on` the first and the fourth kind get Java's values, and the second and the third end as not
supported: "class ... is used by a static initializer that runs once, not in every execution". This refusal is raised
inside an initialiser that the JVM runs once, so the JVM takes that enum or class as failed: a later check in the same
JVM that uses it ends with the `NoClassDefFoundError` of the JVM, which names the refusal as its cause, and not with
"not supported".

With `jmcManagedStatics=on`, code that JMC does not instrument can be the first to use an instrumented class in an
execution. The initialiser then runs at the next step of the program that JMC sees, or not at all, and code that reads
the fields before that gets the value from before the initialiser.

Where that code belongs to a subclass that is not instrumented, the check ends with "not supported" once the subclass
is loaded, and the message names the subclass and the class it extends. This holds for a static method of the subclass,
for an argument that its constructor computes for `super(...)`, and for a subclass with a static initialiser of its own;
it also ends checks of programs that use the subclass correctly, see the paragraph on the option above. Instrument such
subclasses too. With the option, programs of this kind then got Java's values where the library calls a static method of
the subclass or creates an object, and for a method reference to a static method of the subclass; `trust` refused the
program with two threads that are the first to use the subclass. If a library class reads a static field of the
subclass, the check ends with "not supported"; the message names the library class and asks to instrument it as well.
Do not use the option for a program with such a subclass that you cannot instrument. Without the option, `random`,
`pct` and `fair-pct` gave Java's values for programs of this kind; with two threads that are the first to use the
subclass, `trust` without the option gave no wrong value, but most of its checks did not end, or ended as no result
about the program.

Without a subclass a wrong value remains, without a message, if code that is not instrumented reads a static field of
the class through `java.lang.reflect.Field`, a method handle or a `VarHandle` before any other use, or loads the class
with `Class.forName`. If such code writes the field through `Field` first, the initialiser runs after the write and
undoes it. Seen in every check of small programs under the four strategies; `jmcManagedStatics=off` gave Java's
values. Calling a static method or a constructor by reflection, or a static method by a method handle, gave Java's
values with the option. Instrument the code that does so too: `Field` and `Class.forName` then gave Java's values, and
a field read through a method handle or a `VarHandle` ends the check with "not supported", as it does in instrumented
code without the option.

Two more uses in code that is not instrumented give a wrong value with the option, without a subclass:

- `new Base(argument)`, if the argument reads what the initialiser of `Base` writes: Java initialises `Base` before it
  computes the argument, JMC only after it;
- a read of a static field of a class inside the instrumented packages that has a finalizer or is marked
  `@JmcIgnoreInstrumentation`, and that extends a class with a static initialiser: what the initialiser of the upper
  class writes is missing.

Seen in every check of small programs under the four strategies. Java's values came with `jmcManagedStatics=off`, and
also with the option when the code that makes the use was instrumented too.

JMC does not notice these uses without a subclass. With the option it prints one general warning at the start of every
check and replay, whether the program has such a use or not. If you cannot instrument the code, do not use the option
for that program.

## Visualizing the execution graphs

With the `trust` strategy and `debug = true`, JMC records the execution graphs in the report directory
(`build/test-results/jmc-report/` by default). To view them, run from the root of the JMC repository:

```bash
./scripts/visualize_graphs.sh <relative-path-to-graph-files>
```

for example `./scripts/visualize_graphs.sh core/build/test-results/jmc-report/`. The script starts a local web
server; open `http://localhost:8000`.
