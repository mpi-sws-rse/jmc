# JMC — Java Model Checker

JMC is a stateless model checker for Java with two uses:

1. **Model checking concurrent and distributed Java programs.** Shared-memory programs are JUnit tests that run under
   JMC's agent, which instruments the code under test and explores its thread interleavings to find data races,
   atomicity violations, assertion failures and deadlocks. Distributed programs are written against JMC's
   message-passing API (`org.mpi_sws.jmc.api.mp`): processes exchanging messages, whose executions the `must` strategy
   explores ([Must](#must)).
2. **Conformance checking of distributed implementations.** The executions of a message-passing implementation are
   exported as summaries and compared with a specification program, written in Java or in Rust with TraceForge
   ([Conformance checking](#conformance-checking)).

Consider a `Counter` class with two methods, one to `inc`rement the counter and one to `get` its value:

```java
class Counter {
    int value = 0;

    void inc() {
        value++;
    }

    int get() {
        return value;
    }
}
```

Normally you would write a test that spawns multiple threads to increment the counter and then check the final value:

```java
void testCounter() {
    Counter counter = new Counter();

    Thread t1 = new Thread(() -> counter.inc());
    Thread t2 = new Thread(() -> counter.inc());

    t1.start();
    t2.start();

    t1.join();
    t2.join();

    assertEquals(2, counter.get());
}
```

To find potential bugs in this test, all you need to do is annotate the test method with `@JmcCheck` and `@JmcCheckConfiguration`:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 100)
void testCounter() {
    // ... same code as above
}
```

When you run the test, JMC systematically explores thread interleavings to uncover concurrency bugs. If it finds one, it reports the schedule that triggers the failure so you can reproduce and fix the issue.

In this example, JMC finds a bug in the `Counter` class: the final value ends up as `1` instead of `2` because of a lost-update race, in this interleaving:

```text
Main               | T1                  | T2
-------------------|---------------------|--------------------
1. Start(T1)       |                     |
2. Start(T2)       |                     |
                   | 3. Read(value, 0)   |
                   |                     | 4. Read(value, 0)
                   | 5. Write(value, 1)  |
                   |                     | 6. Write(value, 1)
7. Join(T1)        |                     |
8. Join(T2)        |                     |
9. Read(value, 1)  |                     |
```

## Exploration Strategies

JMC's strategies come in three families: random testing (`random`, `pct`, `fair-pct`), systematic exploration (`trust`, and `must` for message-passing programs) and state-space estimation (`testor`, `pestor`, `fj-pestor`, `trust-estimation`, `wg-trust-estimation`, `abs-dag-estimation`). `mp-random` samples message-passing programs, and `mp-state` explores them state by state, visiting each state once. A failing schedule can be replayed (see Replay).

### Random Testing

The `random` strategy explores thread interleavings with a randomized approach, selecting an enabled thread at each scheduling point at random. It offers a quick way to find bugs without exhaustive exploration. While it does not guarantee that every bug is found, it is effective for large state spaces where systematic exploration is infeasible.

`random` is the default strategy in `JmcCheckConfiguration`, so you do not need to specify it explicitly.

#### PCT

The `pct` strategy implements Probabilistic Concurrency Testing (PCT) [5], a randomized, priority-based scheduler that provides a probabilistic guarantee of finding a bug in every run. Unlike `random`, which makes a fresh random choice at every scheduling point, PCT randomizes sparingly: it assigns each thread a random priority and always runs the enabled thread with the highest priority, inserting only a small number of random priority-change points at which it demotes the running thread to force a preemption.

PCT characterizes a bug by its *depth* `d`, the minimum number of ordering constraints between instructions required to trigger it. Many common concurrency bugs have a small depth: ordering errors are typically depth 1, while atomicity violations and circular-lock deadlocks are typically depth 2. For a program that runs at most `n` threads and `k` scheduling steps, a single run of PCT finds a bug of depth `d` with probability at least `1 / (n · k^(d-1))`. Running more iterations increases the probability of finding the bug to any desired level.

You select the target depth with the `bugDepth` parameter (default `3`); PCT then places `d - 1` priority-change points. The step bound `k` is learned automatically across iterations, so you do not need to provide it. Do not choose a depth near or above `k` (the number of steps at which more than one thread can run, which is small in a short program): PCT then changes the priorities at nearly every step, the threads almost only alternate, and most other orders are never tried, although the check completes. To use the `pct` strategy, specify it in the `JmcCheckConfiguration` annotation:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 100, strategy = "pct", bugDepth = 2)
void testCounter() {
    // ... same code as above
}
```

#### Fair-PCT

The `fair-pct` strategy is a fair variant of `pct`. Because pure PCT is a strict priority scheduler, a high-priority thread that busy-waits on a value produced by a lower-priority thread can starve it and prevent the run from terminating. To guarantee progress, `fair-pct` schedules with PCT priorities for a bounded prefix of each run and then switches to uniform-random ("fair") scheduling for the remainder. This preserves PCT's bug-finding ability over the prefix while ensuring the run makes progress.

The switch point is controlled by the `pctFairBound` parameter. A positive value sets an explicit number of priority-controlled scheduling decisions before the switch; the default (`0`) selects automatic mode, in which the bound is the largest number of decisions seen in any previous run, so that only an abnormally long run — the signature of a spin-loop livelock — switches to the fair suffix. To use the `fair-pct` strategy, specify it in the `JmcCheckConfiguration` annotation:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 100, strategy = "fair-pct", bugDepth = 2)
void testCounter() {
    // ... same code as above
}
```

### Systematic Exploration

Systematic exploration (`trust`, and `must` for message-passing programs) uses dynamic partial-order reduction (DPOR) to explore each class of equivalent interleavings once. The exploration is exhaustive when the strategy exhausts its search; a failure or an iteration or time limit can stop it earlier. Expect a longer execution time than with `random`, especially for tests with a large state space.

#### Trust

The `trust` strategy is a state-of-the-art, DPOR-based model checking algorithm [1] for shared-memory concurrent programs. In short, `trust` starts from a random schedule and enumerates all distinct interleavings by commuting thread operations according to a dependence relation.

To use the `trust` strategy, specify it in the `JmcCheckConfiguration` annotation:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 100, strategy = "trust")
void testCounter() {
    // ... same code as above
}
```

#### ConDpor

ConDpor (the `trust` strategy with a `solver`) is a state-of-the-art, optimal concolic DPOR-based model checking algorithm [2] designed to handle data non-determinism in addition to scheduling non-determinism. In concurrent programs, data non-determinism arises from sources such as user input, network delays, and random value generation. `ConDpor` combines an optimized symbolic execution engine, which resolves data non-determinism, with a DPOR-based exploration technique to find all bugs caused by both scheduling and data non-determinism.

Returning to the counter example: if we modify the threads so that each one tosses a coin to decide whether to increment the counter, the test now exhibits data non-determinism on top of scheduling non-determinism. Using the `ConDpor` API, you can model this behavior as follows:

```java
void testRandomCounter() {
   Counter counter = new Counter();

   Thread t1 = new Thread(() -> {
      SymbolicBoolean x = new SymbolicBoolean("x"); // Define a symbolic boolean variable x
      SymbolicFormula smFrm = new SymbolicFormula(); // Create a symbolic formula manager
      if (smFrm.evaluate(x)) { // Evaluate x
         counter.inc();
      }
   });

   Thread t2 = new Thread(() -> {
      // Same code as t1
   });

   t1.start();
   t2.start();

   t1.join();
   t2.join();
}
```

Under the hood, `ConDpor` explores all possible interleavings of the threads while also considering both possible values of the symbolic variable `x` (`true` and `false`). To use the `ConDpor` strategy, specify it in the `JmcCheckConfiguration` annotation:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 100, strategy = "trust", solver = "z3")
void testRandomCounter() {
    // ... same code as above
}
```

You can choose the solver used for concolic execution with the `solver` parameter. Supported SMT solvers include `z3`, `cvc5`, `cvc4`, `mathsat5`, `yices2`, and `princess`. Only `z3` comes with JMC. The solver must support bit-vectors and several provers at a time, so `opensmt`, `smtinterpol`, and `boolector` cannot be used.

The `ConDpor` API supports booleans and integers, so you can define symbolic variables of these types and combine them into unquantified symbolic formulas, which are then evaluated to obtain concrete values for the symbolic variables. A symbolic integer is a Java `int` of 32 bits: arithmetic on it wraps around, and `/` and `%` are those of Java. A divisor that can be zero is not supported: the check can end with an error, and the solver takes a result that Java does not have.

#### Must

For distributed programs, JMC provides the `must` strategy, a DPOR-based algorithm for message-passing protocols [3].
The program is written against the message-passing API `org.mpi_sws.jmc.api.mp`: it spawns processes
(`MpProcess.spawn`), which exchange immutable messages (records implementing `MpMessage`) with `Channel.send` and
`Channel.recv` under a communication model, the FIFO peer-to-peer model (`P2P`) or the fully asynchronous one
(`ASYN`). `must` systematically explores the distinct executions under that model: they differ in which send a receive reads
from, in whether a nonblocking receive finds nothing, or in the outcome of a nondeterministic choice (`Nondet`).

As an example, main is a bank account that starts at 0, and two client processes send it a deposit and a withdrawal of
10. The two messages race, so main can receive them in either order:

```java
record Deposit(int amount) implements MpMessage {}
record Withdraw(int amount) implements MpMessage {}

@JmcCheck
@JmcCheckConfiguration(strategy = "must", numIterations = 100)
void testAccount() {
    CommunicationModel m = CommunicationModel.P2P;
    Tid account = MpProcess.self();
    MpProcess.Handle a = MpProcess.spawn("depositor", () -> Channel.send(m, account, new Deposit(10)));
    MpProcess.Handle b = MpProcess.spawn("withdrawer", () -> Channel.send(m, account, new Withdraw(10)));

    int balance = 0;
    for (int i = 0; i < 2; i++) {
        MpMessage msg = Channel.recv(m);
        balance += msg instanceof Deposit d ? d.amount() : -((Withdraw) msg).amount();
        assertTrue(balance >= 0, "the balance went negative");
    }
    a.await();
    b.await();
}
```

Without the assertion, `must` explores exactly two executions, one per arrival order, and exhausts its search before
the 100 iterations. With the assertion, it finds the execution in which the withdrawal arrives first, and the
failure stops the test. A failed assertion or an uncaught exception in main or in any spawned process fails the test
([docs/must-api.md](docs/must-api.md#failures-finally-assertions)); a blocked execution, such as a message-passing
deadlock, does not by itself. The exploration is exhaustive only when `must` exhausts its search, not when it stops
at a failure or at the iteration or time limit. The API, its rules and the communication models are described in
[docs/must-api.md](docs/must-api.md); [MpMustCheckTest](integration-test/src/test/java/org/mpi_sws/jmc/test/mp/MpMustCheckTest.java)
runs this example.

Which strategy supports which model and operation:

| | `must` | `mp-state` | `mp-random` | other strategies |
|---|---|---|---|---|
| `P2P`, `ASYN`, `CD` | explored exhaustively | explored exhaustively | sampled | refused |
| `MBOX` | refused | explored exhaustively | sampled | refused |
| `Monitors` (notify under `CD`) | explored exhaustively | explored exhaustively | sampled | refused |
| send, blocking and non-blocking receive with guards, `Nondet` over several options | yes | yes | yes | refused |
| spawn, create and start, await of a process that finished, `assume(true)` | yes | yes | yes | ordinary thread events |
| `assume(false)`, await of a blocked process, daemons (main's final drain) | yes | yes | yes | refused |
| models mixed in one program | `P2P`, `ASYN` and `CD` | any | any | – |
| summary export (one declared model, `MpProgram.model()`) | yes | no | yes (sampled) | no |
| online check, graph store, split runs | yes | no | no | no |

`must` explores one execution per execution graph and stores no states. `mp-state` is a depth-first search over the
program's states that remembers the states it has visited, so it also ends on programs whose executions are many
but whose states are few; it needs every process to get the same id in every execution
([docs/must-api.md](docs/must-api.md#the-mp-state-strategy)).

`must` refuses an unsupported model with a fault that names it (`... uses model MBOX, which must does not support
(p2p, asyn and cd only)`); the named launcher exits 2 on it. An export also needs the program's declared roles, its shape and
encodable values ([docs/must-api.md](docs/must-api.md)).

##### Conformance checking

`must` can also check a distributed implementation against a specification: the explored executions of the
implementation are exported as summaries, the observable behaviour of each execution, and compared with the summaries
of a specification program. The specification is a second program, in Java with this API or in Rust with TraceForge.

For this, the program implements `MpProgram`: its `run()` is main's body, and the other methods name the program and
its communication model and give the roles of its processes, which the exported summaries record. This one has a
client that sends `Ping(n)`, with `n` chosen nondeterministically, and a server that answers `Pong(n)`
([docs/examples/pingpong/PingPong.java](docs/examples/pingpong/PingPong.java)):

```java
public final class PingPong implements MpProgram {
    @Tag("Ping") public record Ping(int n) implements MpMessage {}
    @Tag("Pong") public record Pong(int n) implements MpMessage {}
    private static final CommunicationModel M = CommunicationModel.P2P;

    @Override
    public void run() {
        MpProcess.Pending client = MpProcess.create("client"); // its Tid exists before it runs
        MpProcess.Handle server = MpProcess.spawn("server", () -> {
            Ping p = Channel.recv(M, Ping.class);
            Channel.send(M, client.tid(), new Pong(p.n()));
        });
        MpProcess.Handle c = client.start(() -> {
            int n = Nondet.choose(List.of(1, 2));
            Channel.send(M, server.tid(), new Ping(n));
            Pong r = Channel.recv(M, Pong.class);
            assert r.n() == n : "the answer must echo the request";
        });
        server.await();
        c.await();
    }

    @Override public String programName() { return "pingpong"; }
    @Override public String size() { return "1"; }
    @Override public CommunicationModel model() { return M; }
    @Override public List<String> rolesInSpawnOrder() { return List.of("server", "client"); }
}
```

The launcher, `org.mpi_sws.jmc.mp.cli.MpLauncher`, is part of the `jmc` jar from release 0.3.0 on (and of `jmc-agent`,
which bundles JMC's dependencies). Its former name, `org.mpi_sws.jmc.mp.launch.MpLauncher`, still works for one
release and is deprecated; so is `org.mpi_sws.jmc.mp.launch.MpProgram`. From the JMC root:

```bash
CP=$(./gradlew -q -I docs/tools/mp-classpath.gradle :core:printMpClasspath)
javac -d docs/examples/build -cp "$CP" docs/examples/pingpong/PingPong.java
L="java -ea -cp $CP:docs/examples/build org.mpi_sws.jmc.mp.cli.MpLauncher"
$L count  --program example.PingPong                       # count the executions
$L export --program example.PingPong --out spec.jsonl      # export the summaries
$L online --program example.PingPong --spec spec.jsonl     # check online against them
```

The first run prints `ran: 2 iterations` and `graphs: 2 distinct complete, 0 distinct blocked`; the last prints
`verdict: conforms`. `$L --help` lists the commands and their options.

Without a checkout, the `jmc-agent` jar alone is enough: it bundles JMC and its dependencies, and the launcher needs
no `-javaagent`. The thin `jmc` jar alone is not: it needs its runtime dependencies (Gson, Log4j, ...) on the class
path, as a Maven or Gradle dependency on `org.mpi-sws.jmc:jmc:0.3.0` brings them. With your program in `PingPong.java`:

```bash
curl -fLO https://repo1.maven.org/maven2/org/mpi-sws/jmc/jmc-agent/0.3.0/jmc-agent-0.3.0.jar
javac -d classes -cp "jmc-agent-0.3.0.jar" PingPong.java
L="java -ea -cp jmc-agent-0.3.0.jar:classes org.mpi_sws.jmc.mp.cli.MpLauncher"
$L --help
$L export --program example.PingPong --out spec.jsonl
$L online --program example.PingPong --spec spec.jsonl
```

Next: [docs/must-api.md](docs/must-api.md) (the API), [docs/conformance.md](docs/conformance.md)
(the workflow, the launcher, verdicts), [docs/modelling.md](docs/modelling.md) (porting an implementation) and
[docs/agent-quickref.md](docs/agent-quickref.md). The full workflow, the benchmarks and case studies, and the
specification side with TraceForge are in the daavar framework repository: <https://github.com/joulook/daavar>.

### State-Space Estimation

JMC also supports several estimation-based strategies that estimate the size of a concurrent program's state space using a DPOR-based representation of interleavings. In other words, JMC can estimate the number of distinct interleavings of a concurrent program without exploring all of them. This is useful for comparing the complexity of different tests or deciding which strategy to use for a given test. It can also indicate how long a systematic exploration is likely to take, and, when paired with the random strategy, it gives a precise notion of coverage as the percentage of interleavings explored out of the total.

Two checks of a test with the same `seed` get the same estimates, trial by trial. Without a `seed`, each check draws a new one, which the log names. With a `timeout`, the number of trials can still differ.

#### Testor

The `testor` strategy is a budget-aware, polynomial-time, unbiased estimation algorithm (Algorithm S) [4] built on top of stateless DPOR-based model checking and stochastic enumeration techniques. It estimates the size of the state space by running `b` (budget) copies of the Trust-based estimation algorithm (Algorithm T) [4] in parallel, producing a precise estimate within a reasonably short time and modest budget, even for tests with a large state space.

To use the `testor` strategy, specify it in the `JmcCheckConfiguration` annotation:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 10, schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO,
        strategy = "testor", budget = 3, timeout = 60000L)
public void testCounter() {
   // ... same code as above
}
```

The `numIterations` parameter sets the number of trials of the `testor` algorithm to run, and the `budget` parameter sets the number of parallel copies of Algorithm T to run in each trial. The `timeout` parameter sets the time limit, in milliseconds, for the entire `testor` run across all trials, giving you control over the algorithm's execution time.

The `schedulingPolicy` parameter selects the scheduling policy for the underlying Trust-based estimation algorithm (Algorithm T), either `FIFO` or `LIFO`. The estimation result of each trial is stored in a file under `build/test-results/jmc-report/`.

Note that with a budget of 1, the `testor` strategy is equivalent to running Algorithm T. To run Algorithm T, we recommend its optimized implementation, the `trust-estimation` strategy, which you can specify as follows:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 10, schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO,
        strategy = "trust-estimation", timeout = 60000L)
public void testCounter() {
   // ... same code as above
}
```

To reduce the variance of Algorithm T, we implemented a variant, `wg-trust-estimation`, which assigns weights to the forward and backward revisit options in the algorithm. The weights are not corrected in the estimate, so it is biased. You can specify it as follows:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 10, schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO,
        strategy = "wg-trust-estimation", timeout = 60000L)
public void testCounter() {
   // ... same code as above
}
```

#### Pestor

The `pestor` strategy is a polynomial-time, unbiased estimation algorithm based on Algorithm P [4] that runs on top of the `random` strategy. Compared to `testor`, it has higher variance but runs faster per trial because it relies on a lighter-weight exploration strategy. A good estimate can need tens of thousands of trials. To use the `pestor` strategy, specify it in the `JmcCheckConfiguration` annotation:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 10, strategy = "pestor", timeout = 60000L)
public void testCounter() {
   // ... same code as above
}
```

To reduce the variance of the `pestor` strategy, we implemented a variant, `fj-pestor`, designed for fork-join-style concurrent programs. It uses a custom scheduling strategy that excludes thread creation and termination events from scheduling decisions, which reduces estimation variance for such programs. You can specify it as follows:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 10, strategy = "fj-pestor", timeout = 60000L)
public void testCounter() {
   // ... same code as above
}
```

`pestor`, `fj-pestor` and `abs-dag-estimation` refuse a program that takes a lock, because their estimate would be wrong. Monitors, updates of atomic variables and changes of concurrent collections take one. `abs-dag-estimation` is experimental: its estimates are wrong also for programs without locks.

### Replay

When JMC finds a bug, it saves the failing schedule in the report directory (`build/test-results/jmc-report/` by default) as `replay_trace.json`. Only `trust` replays this schedule. Under `random`, `pct`, `fair-pct` and `mp-random` a replay runs the whole check again, so the configuration must name the seed of the failed check, which JMC logs as `Using seed`. The replay fails if any task fails. To replay a schedule, add `@JmcReplay` to the test, keeping its configuration:

```java
@JmcCheck
@JmcCheckConfiguration(numIterations = 100)
@JmcReplay
void testCounter() {
    // ... same code as above
}
```

A stored seed or schedule belongs to the version of JMC that made it. With this version, an earlier one may not repeat the same execution. Two common kinds of programs are concerned: those with a class whose constructor can give its object to other code (a call of a method is enough) before it writes a final field, because accesses to that field are now steps; and those compiled with `javac` that `switch` over an enum, also in one thread only, because the table for the `switch` no longer has steps. Other programs can differ too. JMC does not notice this: `trust` applies a stored schedule to whatever steps the program now has, so a replay can run another execution, end without the failure, or not end. The same holds after any change of the program. Until JMC reports a schedule that no longer fits, do not trust a replay that ends as completed after a change of the program or of JMC: it does not show that the bug is gone. Even without a change, a green `@JmcReplay` test does not always show that the bug is gone: a failure that depends on something JMC does not choose, such as the numbers of `new Random()` or the clock, may not come again, and under `random`, `pct`, `fair-pct` and `mp-random` the check must run as many executions as the failed one did. Run the full check again, and store the new seed or schedule if it fails.

Message-passing executions are replayed from their witness graphs with the launcher's `replay` command ([docs/conformance.md](docs/conformance.md#graph-stores-and-replay)).

## Requirements

- Java 17+
- Gradle 8.4+

## Getting Started

The library is on Maven Central as `org.mpi-sws.jmc:jmc`:

```kotlin
testImplementation("org.mpi-sws.jmc:jmc:0.3.0")
```

```xml
<dependency>
  <groupId>org.mpi-sws.jmc</groupId>
  <artifactId>jmc</artifactId>
  <version>0.3.0</version>
  <scope>test</scope>
</dependency>
```

Tests of ordinary Java code also need the instrumentation agent, `org.mpi-sws.jmc:jmc-agent:0.3.0`, passed to the
test JVM with `-javaagent`; the Gradle plugin below adds both.

### Simple Project

Add the JMC Gradle plugin to your `build.gradle.kts`:

```kotlin
plugins {
    java
    id("org.mpi_sws.jmc.gradle") version "0.3.0"
}

jmc {
    version = "0.3.0"
    instrumentingPackage = listOf("com.example")
}
```

The plugin resolves the JMC agent and library JARs, adds the library as a `testImplementation` dependency, and attaches the agent to all `Test` tasks. Run your tests as usual:

```bash
./gradlew test --tests com.example.CounterTest
```

The library and the agent are on Maven Central; the plugin is not yet on the Gradle Plugin Portal. Build it and publish it to your local Maven repository from a clone of JMC (this publishes the library and the agent too):

```bash
./gradlew publishToMavenLocal
```

Then add `mavenLocal()` to `pluginManagement.repositories` in your `settings.gradle.kts` and to `repositories` in your build:

```kotlin
pluginManagement {
    repositories {
        mavenLocal()
        gradlePluginPortal()
        mavenCentral()
    }
}
```

### Multi-Project Build

For projects that mix JMC and non-JMC tests (e.g. Apache Iceberg), use `target` to point at a subproject and `testTask` to create a dedicated task. This keeps the regular `test` task unaffected.

In the root `build.gradle`:

```groovy
buildscript {
    repositories {
        gradlePluginPortal()
        mavenLocal()
    }
    dependencies {
        classpath 'org.mpi_sws.jmc.gradle:org.mpi_sws.jmc.gradle.gradle.plugin:0.3.0'
    }
}

apply plugin: 'org.mpi_sws.jmc.gradle'
jmc {
    version = "0.3.0"
    target = ":iceberg-core"
    testTask = "jmcTest"
    instrumentingPackage = ["org.apache.iceberg"]
    excludedPackages = ["org.apache.iceberg.relocated"]
}
```

The plugin creates a `jmcTest` task on the target subproject. Run JMC tests with:

```bash
./gradlew :iceberg-core:jmcTest --tests org.apache.iceberg.TestInMemoryCatalogJmc
```

Regular tests still run normally with `./gradlew :iceberg-core:test`.

### Plugin Configuration

| Property               | Type    | Description                                                                                 | Default                          |
|------------------------|---------|---------------------------------------------------------------------------------------------|----------------------------------|
| `version`              | String  | JMC version                                                                                 | `"0.3.0"`                        |
| `instrumentingPackage` | List    | Packages to instrument; one is required, and those of your program have to be named         | `[]`                             |
| `excludedPackages`     | List    | Packages to skip                                                                            | `[]`                             |
| `instrumentationLevel` | String  | Instrumentation granularity: `"full"` or `"sync_points_only"` (see below)                   | `"full"`                         |
| `scalaLibrary`         | boolean | Instrument the Scala library (`scala.*`) too (see below)                                    | `false`                          |
| `arrayElements`        | boolean | Whether accesses to array elements are events under `trust` (see below)                     | `true`                           |
| `managedStatics`       | boolean | Initialise a class at its first use in each execution (see below)                           | `false`                          |
| `target`               | String  | Subproject path (e.g. `":iceberg-core"`). Empty = current project.                          | `""`                             |
| `testTask`             | String  | Task name (e.g. `"jmcTest"`). Creates the task if it doesn't exist. Empty = all Test tasks. | `""`                             |
| `debug`                | boolean | Dump instrumented bytecode to disk                                                          | `false`                          |
| `debugPath`            | String  | Where to dump instrumented bytecode                                                         | `"build/generated/instrumented"` |
| `agentJar`             | String  | Maven coordinates of the agent                                                              | `"org.mpi-sws.jmc:jmc-agent"`    |
| `libraryJar`           | String  | Maven coordinates of the library                                                            | `"org.mpi-sws.jmc:jmc"`          |

### Instrumentation Levels

JMC supports two instrumentation levels that control how much bytecode instrumentation is applied:

- **`full`** (default) — instruments every field read/write (`GETFIELD`/`PUTFIELD`/`GETSTATIC`/`PUTSTATIC`) with yield points. This provides the finest-grained interleaving exploration and maximum bug-finding power, but creates a large state space that can be slow for big codebases.

- **`sync_points_only`** — only instruments synchronization operations: lock acquire/release, thread start/join, atomic operations, and volatile accesses. Plain field read/write instrumentation is skipped. This dramatically reduces the state space and is suitable for initial exploration of large projects where most fields are accessed under locks or via atomics.

Example usage:

```kotlin
jmc {
    version = "0.1.2"
    instrumentingPackage = listOf("com.github.benmanes.caffeine.cache")
    instrumentationLevel = "sync_points_only"
}
```

A check with `trust` and `sync_points_only` says that it is incomplete: it does not see the plain fields and array elements.

### Array elements

Under `trust`, every access to an array element in instrumented code is an event. `arrayElements = false` (agent option
`arrayElements=false`) switches this off; a check of a program that uses an array then says that it is incomplete. See
the [user guide](docs/User%20guide.md#array-elements).

When using the agent directly (without the plugin):

```
-javaagent:jmc-agent.jar=instrumentingPackages=com.example,instrumentationLevel=sync_points_only,jmcRuntimeJarPath=jmc.jar
```

### Static initialisers

With `managedStatics = true` (agent option `jmcManagedStatics=on`), each execution initialises an instrumented class at its first use, instead of running its static initialiser again at the start of an execution. So its static fields keep no values from an earlier execution, except those of an enum or of a class with a finalizer. `random` and `pct` then accept classes whose initialisers need each other, if none of them is an enum, an interface or a class with a finalizer and no other thread uses them meanwhile. The released agent 0.3.0 does not have this option and ignores it without a message. The setting `managedStatics` has been tried in Groovy build files with Gradle 8.4, but not yet in a Kotlin build file or with Gradle 9. The main costs:

- Only `random`, `pct`, `fair-pct` and `trust` support this: under another strategy, a check ends with "not supported" at the first use of a class that has to be initialised in this way.
- `trust` also refuses a class with a static initialiser that is first used after a thread was started, if two threads use it.
- Code outside a check cannot use an instrumented class with a static initialiser before an execution has initialised it. So an ordinary JUnit test of a class with a static logger can fail with "not supported: class ... has a static initializer and is used outside a check". Without `testTask`, every `Test` task has the agent. The task that `testTask` creates runs all tests of the project, so select the JMC tests, for example with `--tests`.

The [user guide](docs/User%20guide.md#programs-that-do-not-repeat-an-execution) lists more uses that are refused, for example a class outside the instrumented packages that uses a static field of one inside.

### Scala Library

By default the classes of the Scala library (`scala.*`) are not instrumented. To instrument them together with the program, set `scalaLibrary = true` in the `jmc` block, or pass the agent option `scalaLibrary=true`:

```kotlin
jmc {
    instrumentingPackage = listOf("com.example")
    scalaLibrary = true
}
```

If the library is not instrumented, a check can pass although the program has a bug, because JMC does not see the accesses to memory inside the library. Two examples:

- Two threads append to one `mutable.ArrayBuffer`, or put into one `mutable.HashMap`, without a lock, and an update of its size is lost. `random`, `pct` and `trust` all miss this.
- Two threads call `trySuccess` on one `Promise`, and the program takes for granted which of them completes it. `trust` can miss this. `random` and `pct` can find it, but they can miss other bugs with a `Promise`, for example if two threads test `isCompleted` and then complete it.

There are more such cases: see the list near the end of this section that begins with "If the library is not instrumented, as by default, a check does not see, and does not report". To look for such bugs, instrument the library as above and use `random` or `pct`. For the collections it can be enough to instrument, next to the packages of your program, only `scala.collection.mutable.` instead of the whole library, as described below; for a `Promise` it is not. Both ways have limits, which the rest of this section gives: for example, with the whole library a correct program can be refused, and under `trust` a check can also hang.

The option `scalaLibrary` is off by default, because JMC without `jmcManagedStatics=on` runs static initialisers again at the start of an execution, and the library has many of them. With `scalaLibrary = true`, a correct program can then be refused with every strategy: if initialisers need each other, as many in the library do, the check ends with "not supported" and "JMC cannot run initializers that need each other again". The message can also say that an initialiser "uses reflection or a handle": for example, an initialiser that runs inside another one builds a `List`, and the library then calls a memory fence through a method handle. Under `trust`, a correct program can also hang, or end with "This is no result about the program". JMC does not find every such dependence, and it runs the initialisers before the program starts. So a correct program can still fail, for example if an initialiser reads what the program wrote before; check by hand whether a failure is one of your program.

The agent option `jmcManagedStatics=on` (in the `jmc` block: `managedStatics = true`), with which each execution initialises a class at its first use, removes this reason for `random` and `pct`, but not for `trust`. A few refusals about initialisers remain with `random` and `pct` too, for example if an initialiser waits for another thread. `trust` does not model yet that a thread waits while another one initialises a class. So it refuses a program, also a correct one, if a class of the library that has a static initialiser is first used after a thread was started, and two threads use it, main included, even one after the other has ended. The check then ends, for example, with "not supported: class scala.runtime.BoxedUnit is used by a task while another task initializes it" or "not supported: class scala.runtime.Statics is first used after a thread was started, by two tasks", and the program often does not name the class itself. This is a refusal and says nothing about the program. So `scalaLibrary` stays off by default for now, also with `jmcManagedStatics=on`.

With `scalaLibrary = true`, `instrumentingPackage` does not have to name the library, `excludedPackages` can leave out all or parts of it, and JMC always leaves out a few classes so that the global pool works outside a check (not always with `jmcManagedStatics=on`, see the next paragraph) and a symbol stays the same object. The agent logs the setting when a program uses the library.

With the agent option `jmcManagedStatics=on`, a class of the library that has a static initialiser and is instrumented cannot be used outside a check before an execution has initialised it. So if the whole library is instrumented, the first use of `ExecutionContext.global` outside a check then throws "not supported: class scala.concurrent.ExecutionContext$ has a static initializer and is used outside a check". If `excludedPackages` names `scala.concurrent.`, the pool works there, but every check in that JVM can then end with "not supported" (see the end of this section on `jmcManagedStatics=on`).

With `scalaLibrary = true`, the rule for [static fields that code outside a check has used](docs/User%20guide.md#instrumented-code-outside-a-check) also holds for the fields of the library. For example, if a set-up (`@BeforeEach`) or an assertion after an earlier check calls `println`, and the program in the check calls it too, the check ends with "not supported: the static field scala.Console$.outVar, which instrumented code outside a check has read". The same holds for `ArraySeq.empty` and the object `scala.util.Random`. Use them only outside the checks or only in the program, print with `System.out.println` in one of the two places, or leave the option off.

To instrument only the mutable collections, leave the library off and name `scala.collection.mutable.` in `instrumentingPackage`, next to the packages of your program:

```kotlin
jmc {
    instrumentingPackage = listOf("com.example", "scala.collection.mutable.")
}
```

Only the named packages are instrumented. With `scala.collection.mutable.` alone your program is left out, and a check of it can pass although it has a bug.

JMC then sees most races inside these collections. It does not see

- races in `mutable.WeakHashMap` and `mutable.StringBuilder`, which work on Java classes;
- races on a `Promise` or a `Future`, which are not in this package. For example, if two threads test `isCompleted` and then complete the promise, the second can throw, but a check can pass with every strategy;
- races on array elements under `random` and `pct` (the result names a limit if an execution shows a race on one), for example an update of an `ArraySeq`, unless `readValues=true` is given. This is an option of the agent and cannot be set in the `jmc` block. The same holds for the elements of your program's own arrays. Under `trust` these accesses are seen by default (see [Array elements](#array-elements));
- copies through `scala.Array$`, and loads, stores and clones through `scala.runtime.ScalaRunTime$` (in `UnrolledBuffer`, `mutable.ArraySeq`, and the objects `AnyRefMap` and `LongMap`), which the prefix does not cover, also with `readValues=true`. A check with `trust` then says that it is incomplete; under `random` and `pct` nothing is said.

Use `random` or `pct` with it: by default, under `trust` a correct program can hang or end without a result, and executions can be lost.

If your own package is in `scala`, for example `scala.concurrent.mytest`, and the library is off, `instrumentingPackage` has to name that package. A prefix that is longer than `scala.` is then instrumented, also if it covers classes of the library. The prefixes `scala` and `scala.` alone do not turn the library on: if `scalaLibrary` is not set, the agent stops at the start with an error. The same holds for `scala.*`: prefixes have no wildcards, so it covers no class. If you set `scalaLibrary = false`, all three are accepted, but no class in the package `scala` is instrumented because of them; `scala` still covers other packages, such as `scalax` and `scalatest`.

The packages of your program always have to be named in `instrumentingPackage`. A prefix shorter than `scala`, such as `sc`, does not cover the package `scala`. A program whose own package is in `scala` is then left out, and a check of it can pass although it has a bug. Only the line in the agent's log says so.

With every setting a check ends with "not supported" if the program uses

- `ExecutionContext.global`, or an `ExecutionContext` made from a `null` executor, which has the same pool;
- a parallel collection (`.par`), its task supports, or their default pools (`ForkJoinTasks.defaultForkJoinPool`, `FutureThreadPoolTasks.defaultThreadPool`);
- a Java future made from a Scala future (`asJava` of `scala.jdk.FutureConverters`);
- a parallel Java stream made from a Scala collection (`asJavaParStream` of `scala.jdk.StreamConverters`). If the library is instrumented, the call that makes the stream is refused by name. If it is not, as by default, the check is refused when a function that the stream runs first does something that JMC sees, such as an access to a field; if no function does, nothing is refused;
- `Await.result` or `Await.ready` on a future that is not completed yet. With `scalaLibrary = true`, `Await` on a completed future works, and with a time limit of zero or less it throws `TimeoutException` as usual;
- `SyncVar.get` or `take` with a time limit above zero, if the variable is empty;
- `remove` or `poll` of a `scala.ref.ReferenceQueue`, or `clear` or `enqueue` of a reference of `scala.ref`;
- `scala.sys.process`: the start of a process, which always makes a thread too, and a wait for a process or its threads that were made before the check. `exitValue()` is refused also if the process has ended. A process made of several, such as a pipe, that still runs when a check starts can end that check with "not supported", because its own threads wait too.

With `scalaLibrary = true` a check also ends with "not supported" if the program uses

- `TrieMap`, which uses atomic field updaters. It cannot be used by leaving it out with `excludedPackages`: it is then refused by name;
- the deserialization of a Scala function, because the library makes it with a method handle that JMC does not know;
- under `trust`, `write` of a `scala.concurrent.Channel` while several threads wait in its `read`, because `trust` refuses `notify()` when several threads wait.

With every setting, JMC leaves `Symbol`, its cache (`scala.UniquenessCache`) and the code for symbol literals as they are, so that two symbols with the same name are the same object in every execution. A check does not see the order in which threads use this cache.

With `scalaLibrary = true`, JMC assumes that `format` and `formatLocal` of a string get their arguments in a sequence of the library. If you pass a sequence class of your own whose `map` returns the sequence itself and whose `toArray` returns an array that other threads have too, a check does not see a race on that array, and `trust` does not say that it is incomplete.

If the library is not instrumented, as by default, a check also refuses

- every `Await.result` and `Await.ready`, and `ready` and `result` called on a future without `Await`, all of them also on a completed future, and also if `excludedPackages` leaves out only `scala.concurrent.impl`;
- `TrieMap`, also if `excludedPackages` leaves out only one of the classes `INodeBase`, `INode` and `MainNode` of its package: making one, and for a map or an iterator made before the check, every operation that reads or changes the content;
- the methods that wait: `SyncVar.get`, `take` and `put`, `Channel.read`, `SyncChannel.read` and `write`.

If the library is not instrumented, as by default, a check does not see, and does not report,

- accesses to memory inside the library: races on a mutable collection, an iterator, a `Promise` or a `Future`, and the orders of these accesses. Only if the library gets an array of your program does a check with `trust` say, in most cases, that it is incomplete;
- locks inside the library, such as the one under which `LazyList` and `Stream` compute an element. If another thread needs such a lock while the computation is suspended by JMC, the check can hang.

If `excludedPackages` leaves out only a part of the library, this holds for that part, and threads and waits in it can stay unseen. Where an instrumented class makes an object of a class that is left out and extends `Thread` or a class of `java.util.concurrent` with shared state, or calls its methods, a check ends with "not supported". For example, if `scala.concurrent.impl` is left out, every `Promise` that the program makes is refused, and so are `Future.successful` and `Future.failed`.

With the agent option `jmcManagedStatics=on`, a part of the library that is not instrumented must not use a static field of a part that is. Nor may it extend a class of the instrumented part that has a static initialiser or a static field that is no constant. If such a class is loaded, every check in that JVM ends with "not supported" and "which is outside the instrumented packages". This happens in every program that uses a Scala collection if `scala.collection.mutable.` is instrumented alone, since `IterableOnceOps`, an interface of all collections, uses its objects. It can also happen with a part that `excludedPackages` leaves out. It does not happen if the whole library is left out, and the few classes that JMC always leaves out are exempt.

A shutdown hook (`scala.sys.addShutdownHook`, `scala.sys.ShutdownHookThread`) is not refused with any setting: its thread runs when the JVM ends, outside every check, as with Java's `Runtime.addShutdownHook`. But if the library is not instrumented, as by default, a check refuses the calls of the program on the `ShutdownHookThread` itself, such as `remove()`.

An instrumented library adds events to each execution, and the strategy `random` then finds a race less often if the threads start far apart. For a program that uses much of the library, use `pct`. By default, `trust` can end without a result if a class of the library is first used after a thread was started.

The refusals are written for Scala 2.13; Scala 2.11 and 2.12 build these classes differently, and some refusals can be missing there. Scala 3 has not been looked at.

#### Example: a race in Apache Spark

The module `spark-test` checks the class `BlockInfoManager` of Apache Spark 4.3.0. JMC finds that a task can get a lock on a block that another task has just removed. The same tests pass with a repaired copy of the class. Start them with `./gradlew --continue :spark-test:testLockRace`, which downloads Spark's jars. `build` and `test` do not download them.

#### Example: classes of published libraries

The module `library-test` has small programs on unmodified classes of Logback, Failsafe, Metrics, Commons Pool and log4j 1.2. JMC finds the known errors of four of these libraries; for the other programs the tests check the number of executions and their outcomes. It also has small programs on threads, locks and atomics, and the tests compare what JMC sees with the results that Java allows. Start them with `./gradlew :library-test:testLibraries`, which downloads the libraries' jars. `build` and `test` do not download them.

## Documentation

- [docs/must-api.md](docs/must-api.md), [docs/conformance.md](docs/conformance.md), [docs/modelling.md](docs/modelling.md), [docs/agent-quickref.md](docs/agent-quickref.md): message-passing programs and conformance checking.
- [docs/User guide.md](docs/User%20guide.md), [docs/Configuration API.md](docs/Configuration%20API.md): JUnit tests under JMC.
- The [User Guide](https://jmc.mpi-sws.org/user_guide/) site: installation, usage, internals.

## References

[1] Michalis Kokologiannakis, Iason Marmanis, Vladimir Gladstein, and Viktor Vafeiadis. "Truly stateless, optimal dynamic partial order reduction." Proceedings of the ACM on Programming Languages 6, no. POPL (2022): 1–28.

[2] Mohammad Hossein Khoshechin Jorshari, Michalis Kokologiannakis, Rupak Majumdar, and Srinidhi Nagendra. "Optimal Concolic Dynamic Partial Order Reduction." In 36th International Conference on Concurrency Theory (CONCUR 2025), pp. 26-1. Schloss Dagstuhl–Leibniz-Zentrum für Informatik, 2025.

[3] Constantin Enea, Dimitra Giannakopoulou, Michalis Kokologiannakis, and Rupak Majumdar. "Model checking distributed protocols in must." Proceedings of the ACM on Programming Languages 8, no. OOPSLA2 (2024): 1900–1927.

[4] A. R. Balasubramanian, Mohammad Hossein Khoshechin Jorshari, Rupak Majumdar, Umang Mathur, and Minjian Zhang. "State Space Estimation for DPOR-based Model Checkers." arXiv e-prints (2025): arXiv-2512.

[5] Sebastian Burckhardt, Pravesh Kothari, Madanlal Musuvathi, and Santosh Nagarakatte. "A Randomized Scheduler with Probabilistic Guarantees of Finding Bugs." In Proceedings of the 15th International Conference on Architectural Support for Programming Languages and Operating Systems (ASPLOS 2010), pp. 167–178.

## License

Apache License 2.0