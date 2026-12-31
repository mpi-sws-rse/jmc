# The Must message-passing API

JMC model checks message-passing programs written against a small API in `org.mpi_sws.jmc.api.mp`. A program is a
set of processes that exchange immutable messages over channels with a declared delivery model, and that may make
nondeterministic choices. The `must` strategy explores every distinct execution (one per execution graph); the
`mp-state` strategy explores every reachable state once; the `mp-random` strategy samples executions.

Runnable example: [`examples/pingpong/PingPong.java`](examples/pingpong/PingPong.java); how to run it is in the
[README](../README.md#conformance-checking).

## Processes: `MpProcess`

| Call | What it does |
|---|---|
| `MpProcess.spawn(role, body)` | creates and starts a process named `role`; returns a `Handle` |
| `MpProcess.create(role)` then `pending.start(body)` | allocates the process (its `Tid` is usable at once, e.g. as a destination) and starts it later; only the creator may start it, at most once, and a created process that is never started fails the execution |
| `MpProcess.spawnDaemon(body)`, `MpProcess.createDaemon()` | a daemon: no role, never visible, not awaitable |
| `handle.await()` | waits for the process to end; rethrows on the awaiting thread whatever ended the process body (e.g. an `AssertionError`) |
| `handle.tid()`, `pending.tid()` | the process's identity, valid in the current execution only |
| `MpProcess.self()` | the caller's `Tid` |
| `MpProcess.assume(cond)` | `assume(false)` stops the calling process there for good, as *blocked*, and its clean-up counts for nothing; the rest of the program continues |

Rules the runtime enforces:
- every spawned process must be awaited (or have ended) before main returns; JMC does not wait for spawned tasks,
  and an execution in which main returns before one has ended fails;
- awaiting a process that ended blocked blocks the caller, and the execution ends blocked;
- a program with daemons runs under `MpProcess.runMain`, which the launcher does for you: after main's body
  returns, main waits until no other task can move, so daemons finish their work; a task that still waits then
  takes no further step. When main returns, every daemon must have ended or be blocked, or the execution fails.
  Once `runMain` has returned in such a program, main must not use this API any more: a further spawn, create, start,
  send, receive, await or choice is an error under `must` and `mp-state` (an enclosing `runMain` is not);
- a daemon that ends blocked on a receive does not make the execution blocked; blocked any other way (for example
  by `assume(false)`) it does;
- no API method may be named `join` or `yield` (the instrumentation rewrites them).

## Channels: `Channel`

```java
Channel.send(M, dst, new Ping(1));                    // never blocks
MpMessage m  = Channel.recv(M);                       // blocking, any message
Ping p       = Channel.recv(M, Ping.class);           // blocking, typed
Ping q       = Channel.recv(M, Ping.class, x -> x.n() > 0);   // blocking, typed with a guard
Optional<MpMessage> r = Channel.tryRecv(M);           // non-blocking
```

- **Models.** `M` is a `CommunicationModel`: `P2P` (FIFO per sender, like TCP), `ASYN` (any pending message may be
  received, like UDP), `CD` (causal delivery) and `MBOX` (one send order per destination). TraceForge calls the
  first three `fifo`, `bag` and `causal`; the summary header writes `p2p`, `asyn`, `cd`. The `must` strategy
  supports **P2P, ASYN and CD**: under `CD` a receive may read only a send that no other matching, unread send to it
  causally precedes, so a monitor fed by several processes sees causally ordered notes in that order. A send or
  receive under `MBOX` fails the run with `must: task N uses model MBOX, which must does not support (p2p, asyn and cd
  only)`. `mp-state` and `mp-random` support all four. All three support monitors.
- **`tryRecv`** returns `Optional.empty()` for "nothing received", and the strategy may choose that outcome *even when
  a message is pending*: an empty `tryRecv` is a behaviour, not a failure. Must explores the empty outcome first.
  An empty `tryRecv` is not an observation: it is not in the exported word (it stays in witnesses).
- **Per-event visibility.** Every send and receive has a twin taking a `Visibility` after the model:
  `Channel.send(M, Visibility.INVISIBLE, dst, msg)`, `Channel.recv(M, Visibility.INVISIBLE, Ack.class)`, and so on.
  An `INVISIBLE` event is left out of the exported words, on any process; the causal counts still go through it, so a
  visible thread can relay through hidden hops and export only its wire events. `VISIBLE` is allowed only on a
  declared visible role (an export or online run fails otherwise; a counting run, which has no roles, does not
  check) and observes the same as the plain call. Visibility changes nothing
  in the exploration, is fixed by the call before a receive reads, and must be the same when an event is replayed
  (a change is reported as nondeterminism). Graph files mark a hidden event with `"hidden":true`.
- **Guards** must be pure and deterministic, read only their argument and captured locals or final fields (under
  `mp-state` captured locals only, see [its restrictions](#the-mp-state-strategy)), never call the JMC API (not even
  `MpProcess.self()`; capture the id before the receive) and never throw. A guard that throws fails the receiver.
- **Final fields** are checked by `must` only, and only with `readValues=true`; without it not even for ownership.
  A constructor must write them before it gives its object to anyone, for example to a process that it spawns; else a
  read by that process, or by a guard, can be too early, and no strategy for message passing reports it. Copy the value
  into a local variable otherwise.
- **Fields** (`must` with the agent option `readValues=true`). A field or array element has, before its first access in
  an execution, the value that is in memory. So an object that was made outside the check keeps what the execution
  before wrote into it; make the objects inside the checked program. Writes by the JDK or by classes that the agent
  leaves out are seen only if they come before the first access of the program.
- **Control flow.** The API's exceptions are JMC control flow. Never catch them: catch nothing broader than your own
  types around a send, receive or choice.

## Which strategy supports what

| | `must` | `mp-state` | `mp-random` | every other strategy |
|---|---|---|---|---|
| `P2P`, `ASYN`, `CD` | yes, exhaustive | yes, exhaustive | yes, sampled | no: a message-passing event fails the run |
| `MBOX` | no: the run fails with the message above | yes, exhaustive | yes | no |
| `Monitors` (send/receive notifications, which use `CD`) | yes, exhaustive | yes, exhaustive | yes | no |
| the objects of `api.mp.sync` (daemons) | yes | yes | yes | no |
| export, online check, graph store | yes | no | export only | no |

### The `mp-state` strategy

`mp-state` (`strategy = "mp-state"`) is an explicit-state search: a depth-first search over the states of the
program that remembers the states it has visited and does not explore a state twice. If the search completes
without an error, every reachable state has been visited, and the program has no reachable assertion failure or
uncaught exception under the restrictions below. It is the better choice when many executions pass through few
states.

- **State.** A process is a thread whose memory the checker cannot read. The strategy sees every event a process
  raises and gives every answer, so it identifies a process's state by the sequence of its events and answers, and a
  global state by these sequences together with the pending messages (and, under `CD`, the causal clocks). By
  default a received message counts by its *value*: which process sent it, and as which of its sends, is left out
  of the receiver's sequence. Everything else must agree for two states to be the same.
- **Decisions.** Each process runs until it waits at a receive, a choice or an `MBOX` send. The search then decides
  one step: a receive reads one deliverable message (or nothing, if it is non-blocking), a choice takes an option, or
  an `MBOX` send is emitted. Other sends, spawns, starts and awaits are executed at once.
- **Errors.** A failed assertion or an uncaught exception in main or in a process ends the search at that first
  error; the log line `mp-state: search ended at an error` lists the decisions that lead to it. (A failure that
  comes up only because the program behaved differently when an execution was repeated is reported without that
  list.) A blocked execution is not an error.
- **Lifecycle rules, checked on every execution.** When main returns, every process that is not a daemon has been
  awaited, by main or by a process that main awaited; every created process has been started; no awaits form a cycle;
  a program with daemons (for example one that uses `api.mp.sync`) runs its whole main through `MpProcess.runMain`:
  once `runMain` has returned in such a program, a further spawn, create, start, send, receive, await or choice
  by main, or a use of an `api.mp.sync` object, is an error (calls that raise no event, such as `MpProcess.self()`,
  and an enclosing `runMain` are not).
- **Restrictions.**
  - *Memory.* Processes communicate only through this API. `mp-state` does not see memory: a process may read and
    write its own objects, but an object that one process changes and another reads is not part of a state, so with
    such sharing the search can miss behaviour, and nothing reports it (with one exception, see *Exceptions*
    below). This includes the atomics of
    `java.util.concurrent`; between processes use the objects of `api.mp.sync` instead.
    Every result of `mp-state` and `must` therefore states this premise: "processes are assumed to share
    nothing outside the API; this is not checked". The log and the launcher print it, also for a check that fails, and
    `JmcModelCheckerReport.getPremise()` returns it. Under `must` with `readValues=true`, or with
    `-Djmc.must.ownership=true`, the sentence says what is left unchecked. With
    `instrumentationLevel=sync_points_only` no access to a field is looked at.
  - *Loops.* A process that loops over memory without ever calling this API (waiting for a shared flag, say) is
    stopped by no bound, and the run does not end.
  - *Exceptions.* The checker ends a process by an exception thrown from a call of this API (a receive, a choice,
    an await, also a send). Code of the process that still runs after that (a `finally` block, a handler) is no
    part of an execution: what it throws is not reported, and its sends, receives, choices and awaits have no
    effect and end it again (a process it starts from one created earlier does not run, and is reported as
    created and never started). The same holds
    for what such code in main throws. If that code returns or throws something else and main awaits the
    process, the execution ends with main blocked and is not counted against `numIterations`. Such code must
    not write memory that another process or main reads (a `finally` block that sets a flag which main tests
    after `runMain`, say): the write is no part of an execution, but it would be seen. A read of such a field
    is reported as an error when the check sees it, that is in instrumented classes of a check that runs with
    the agent (array elements and atomic updates only with the agent option `readValues`). Elsewhere, and for
    memory behind library classes such as a list, it is not noticed, and the check can pass where the program
    fails. Details of this check: an atomic update by such code counts as a write even when it changed
    nothing. A class that only such code has used does not keep what its static initialiser set up there: the
    initialiser runs again when main or a process first uses the class, as in the program. This needs a class
    that JMC initialises again in each execution. Not noticed is an initialiser that changed, while such code ran
    it, an object which existed before. If it wrote a static field of another class there, a later use of that class
    is refused, even where the program's own first use would have made that write.
    A class that the agent does not instrument in full keeps what its initialiser set up when such code ran
    it: not noticed there is an initialiser that recorded its thread or the time, or copied memory that the
    program changes later. An enum keeps it too, but only values that cannot change (a static field of an enum
    that can change is refused): not noticed there is a time or a copied value in such a field.
    Two classes of the same name from different class loaders are not told apart. A process
    that catches every exception around such a call in a loop (`catch (Exception e)` or wider) and calls again
    never ends, and neither does the run; catch the exceptions of your program only.
  - *Other concurrency.* Java locks, `synchronized` blocks, `wait`/`notify` and threads that are not processes of
    this API fail the run.
  - *Static initialisers.* A static initialiser may compute and fill fields but must not call this API. The checker
    runs it again at the start of every later execution, those of later checks in the same JVM and replays
    included, so it must assign every static field it uses, not only
    add to it.
  - *Static fields.* A write to a static field ends the run with "not supported" unless the class that declares
    the field has a static initialiser that JMC runs again before each execution: nothing else would give the
    field its first value back. A class has a static initialiser if it has a static block or a static field with
    an initial value, except a `static final` field whose value is a compile-time constant
    (`static final int N = 3;` alone gives none; an `assert` in the class gives one). Enums and classes that
    the agent does not instrument have none that JMC runs again,
    so a write to their static fields from outside is refused too. Give the class a static initialiser that
    assigns the field, or keep the value in an object of the process. A write made inside the static initialiser
    of a class (not of an interface) is accepted, because the checker runs the initialiser again. Known holes,
    where the run can pass or fail wrongly:
      - in a class that has a static initialiser, a static field that the initialiser does not assign
        (`static int x;` beside `static int y = 1;`) keeps its value from one execution to the next, and so does
        an object that the initialiser does not create anew; the same holds for a field that the initialiser
        assigns on some of its runs only, or from what was there before (a counter of another class that it
        advances gives 1, then 2);
      - an initialiser that reads a static field of another class is run again before the execution starts: it
        copies the initial value where the program had already changed the field before it first used the class;
      - the initialiser of an interface, an enum or a class the agent does not instrument runs once in the JVM:
        the objects it creates and what it does to other classes are not renewed; an initialiser that failed
        with an exception is not run again either, and what it wrote before stays;
      - initialisers are run again before the execution starts, in the order in which they finished: a write
        that an initialiser makes to a field of another class is already there in an execution that does not use
        the writing class or reads the field before using it; initialisers that need each other in a cycle are
        refused, and a dependence that goes through no static field (a file, a system property) is not seen;
      - a refused write has happened: a later check in the same JVM starts from its value, as it does for
        everything else in this list that an initialiser does not give back or computes from what was there
        before;
      - a write by code that still runs after the check has ended its process (a `finally` block, say) is not
        looked at;
      - a write that the agent does not report is not seen: by an enum's own code to a field of another class (the
        result names the enum, but not for what its constructor or static initialiser writes directly),
        by a class the agent does not instrument, by a `Field.set` that the program calls through
        `Method.invoke`, and by a handle that a library invokes. A direct `Field.set` is seen; a write by a
        `VarHandle` or `Unsafe` ends the run with "not supported", except in an enum's own code;
      - in a program with a class loader of its own, a write through a subclass can be judged by the subclass
        where the class is not found by the thread's context class loader.
    The check is made under the agent only, and not with the agent option
    `instrumentationLevel=sync_points_only`,
    which reports no field access.
  - *Guards.* A guard runs on the checker's own thread. Under the agent it may read its argument through record
    accessors and use captured local values. A field access that the agent reports as an event (a non-final
    field, a static field that is not a compile-time constant, an enum constant) fails the run when it happens
    inside a guard, so copy such a value into a local variable before the receive.
  - *Process ids.* Every process must get the same id in every execution. This holds when only main creates
    processes and objects of `api.mp.sync`; the run fails with a message that says so otherwise.
  - *Scope.* The visited states are kept in memory. `mp-state` has no export, no online check and no graph store;
    use `must` for conformance checking.
- **Running it.** `@JmcCheckConfiguration(strategy = "mp-state", numIterations = N)`. One iteration is one execution
  of the program, and the search ends by itself when no state is left. A test in which no error is found passes
  whether or not the search was finished. If the bound on iterations, a limit of `mp-state`, a nearly full heap or the
  program itself ended it or cut an execution, the report of the check says "incomplete" with the reason (with
  each of them, if a limit cut an execution and something else then ended the search); if the timeout did, the report
  has the timeout as its error message. One line of the log says how the search ended:
  - `mp-state: search complete, every reachable state was visited`: the result is exhaustive;
  - `mp-state: search NOT complete, the check ended (iterations or time ran out)`: `N` iterations or the timeout
    (which the checker also logs as an error) were used up first; raise them;
  - `mp-state: search NOT complete, a bound of the search or its time limit was reached`: a path was longer than
    100,000 decisions, or the processes ran 1,000,000 steps between two decisions or after the last one, while
    the execution was being finished;
  - `mp-state: search NOT complete, the heap is nearly full`: the heap of the JVM filled while the search ran,
    as a rule with the states it remembers: at least 90 % of its greatest size was in use, and still at least
    80 % after a collection. Give the JVM more memory or check a smaller instance.
    `-Djmc.mpstate.maxHeapPercent=P` sets the first number (the second is 10 points lower), 0 turns the check
    off. The heap is looked at between two executions only, so one execution that fills it alone is not
    stopped; and in a JVM that does not collect on request (`-XX:+DisableExplicitGC`) the search is stopped
    at the first number, garbage included.

  A program that is not deterministic (when an execution is repeated it sends, receives or chooses differently,
  or exceeds the 1,000,000 steps) does not pass: the test fails with a message that says the program is not
  deterministic. This is a condition on the whole program: it must do the same in every execution, given the
  same answers of the strategy. A difference is reported when a repeated path meets it; one that no repeated
  path meets is not seen (a counter outside the check that a process puts into a message after its last
  repeated decision, say, with the default big steps). The timeout is looked
  at between two executions; it does not interrupt one. A program that uses an object of `api.mp.sync` runs its
  body through `MpProcess.runMain` inside the test method.

## Choices: `Nondet`

```java
int n       = Nondet.choose(List.of(1, 2, 3));   // one of the options
int i       = Nondet.chooseIndex(3);             // 0, 1 or 2
boolean b   = Nondet.chooseBoolean();            // index 0 is true
```

The option list is finite and ordered; index 0 is explored first by Must. A singleton list (or `chooseIndex(1)`)
returns its only option without a choice event.

## Messages: `MpMessage` and `@Tag`

A message is a record that implements `MpMessage`, is immutable, compares by value and refers to processes only
through `Tid`. For export (conformance checking) every record carries a `@Tag` that both programs of a comparison
declare identically:

```java
@Tag("Ping") public record Ping(int n) implements MpMessage {}
```

| Allowed in a message | Encoded as |
|---|---|
| `boolean`, `byte`, `short`, `int`, `long` (and boxes) | JSON boolean or integer |
| `String` | JSON string |
| an `enum` constant | `{"t":"<name>","f":[]}` |
| a `@Tag` record (nested too) | `{"t":"<tag>","f":[fields in declaration order]}` |
| `Optional` | `{"t":"Some","f":[v]}` or `{"t":"None","f":[]}` |
| `List` / `Set` | array in order / array sorted by encoded bytes |
| `Tid` | the role name of that process |

Refused at export, with a message naming the field: `null` (use `Optional`), `float`/`double`, maps, arrays, other
classes, and records without `@Tag`. Strings must be valid Unicode, and the elements of a set must encode
differently (a set holding both `Integer` 1 and `Long` 1 is refused).

## Programs: `MpProgram`

A program to export implements `MpProgram` (package `org.mpi_sws.jmc.mp.cli`; the former
`org.mpi_sws.jmc.mp.launch.MpProgram` is a deprecated alias for one release):

| Method | Meaning |
|---|---|
| `programName()`, `size()` | written in the export header; identical in both programs of a comparison |
| `model()` | the model of every send and receive |
| `rolesInSpawnOrder()` | the declared roles, distinct, in any order (the name is historical); `declaredRoles()` returns it |
| `visibleRoles()` | the roles whose events are compared; default: all declared roles |
| `payloadNameableRoles()` | invisible roles whose `Tid` may appear in a visible message; default: none |

Roles are non-empty ASCII names, not `main`, not starting with `~`. Invisibility is a projection: the events of an
invisible process are explored but not written to the summary.

## Shape rules for export

An exported program has a fixed shape, which `must` checks (each violation fails the run with the message shown):

| Rule | Message (after `must: `) |
|---|---|
| main sends nothing | `main performs a send` |
| main receives nothing | `main performs a receive` |
| only main starts ordinary processes | `process N was spawned by process P` |
| main starts every process before its first await | `process N was spawned after main's first await` |
| only main awaits | `process N awaits another process` |
| main awaits every process | `process(es) [..] were never awaited by main` |
| every process has a declared role, spawned once | `process X has no role; ...`, `process X has role R, which is not declared [..]`, `role R is spawned more than once`, `declared role R was never spawned` |

Daemons are exempt from the spawn and await rules: any process may start a daemon, at any time.
When main returns, every daemon must have ended or be blocked.

## Identities

A `Tid` is valid only in the execution that created it. Do not keep `Tid`s across executions, store their numbers,
or compute ids: ids restart in every execution and are reused. To address a process, use its `Handle`, its `Pending`
or, inside the process, `MpProcess.self()`. In an exported message a `Tid` is written as the role of its process: a
visible message may name main, a visible role or a payload-nameable role, never a daemon.

## Failures, `finally`, assertions

- A process whose body throws fails the execution, whether or not it is awaited; the run reports it as
  `process X (task n) failed: ...` and the launcher exits 1.
- A failed assertion in any process, or in main (also in the last execution), makes the run fail with exit 1. Java's
  `assert` statements need `-ea` on the launcher's JVM; `throw new AssertionError(...)` works without it. The
  launcher tests `exit1_assertionInProcess`, `exit1_assertionInMain` and `exit1_assertionInMain_onLastIteration`
  (`core/src/test/java/org/mpi_sws/jmc/mp/launch/MpLauncherTest.java`) prove this.
- A `finally` block of a process may run after the process was stopped; it must not block or loop. Under `must`,
  `mp-state` and `mp-random` a call of this API from such code has no effect and stops the process again, what the code
  throws is no failure, and a process it starts does not run; the verdict is that of the program without that code. The
  same holds for shared memory if the check models it under `must`; but if such code writes a static field, and another
  process or main uses a static field of the same class, the run ends with "ownership". Without `readValues` and the
  ownership check `must` does not look at fields, and the write is seen. A process is stopped in this way only when no
  process can run any more, when main has returned and it is a daemon, or when the search has finished with this
  execution. Under `mp-state`, what such code writes to shared memory is not covered, nor what a process other than main
  does after it has awaited a stopped process that went on. All this is about a process that waits or whose assumption
  has failed. `JmcAssume.assume(false)` does the same as `MpProcess.assume(false)` under `must` and `mp-random`;
  `mp-state` does not accept it.
