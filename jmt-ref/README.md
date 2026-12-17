# jmt-ref

A bounded reference checker for the Java memory model of the Java Language Specification, third
edition (section 17.4), restricted to plain and volatile accesses and compare-and-exchange on
volatile locations. It is an oracle for tests, not a model checker: it enumerates every consistent
execution of a small loop-free program over fixed-width integers and decides validity of an
execution by exhaustive search for a justification (section 17.4.8).

It does not depend on the other modules, and it is not meant to be merged into the main branch:
it is the answer key against which the checker in `core` is tested, and a test bed for the
statements of the theory.

## Contents

| Class | Role |
|---|---|
| `Program`, `Stmt`, `Expr`, `Litmus`, `RandomPrograms` | programs: syntax, litmus parser, random generator |
| `ThreadRun`, `Threads`, `Executions`, `Exec` | all consistent executions of a program, by enumeration |
| `Justifier`, `StageSearch` | validity of an execution, by exhaustive search |
| `TheoremCheck`, `LazyCheck` | tests of the statements on stage states and lazy states |
| `PinnedRuns` | generator of executions by running the program with given unjustified reads |
| `LazyExplorer` | exploration of the valid executions without a store, compared with `StageSearch` |
| `Main` | command line |

## Use

```
./gradlew :jmt-ref:installDist
jmt-ref/build/install/jmt-ref/bin/jmt-ref [--omega N] [--single] [--count] test.java.litmus...
```

- Input: the Java litmus format of herd (see `Litmus`).
- Output per test: `Observation <name> Sometimes|Never`, the verdict of the test's `exists`
  condition over the valid executions, followed by the number of consistent, well-behaved and
  matching executions.
- `--omega N`: bit width of values (default 8). Every value a read can receive is enumerated, so
  the cost grows with `2^N` per read that takes part in a cycle of reads and writes.
- `--single`: skip the causality requirements; every consistent execution counts.
- `--count`: also decide validity of every execution and print the number of valid ones.

## Limits

- At most 63 events per execution and 63 distinct keys per program.
- No final fields, fences, wait/notify, or access modes other than plain and volatile. Thread
  start and join are supported in programs built in code (`Stmt.Start`, `Stmt.Join`), not in
  the litmus format: a thread is started and joined by one other thread, and joined only after
  it is started.
- Monitors are supported in programs built in code (`Stmt.Sync`): a block may contain a
  block of the same monitor, and its lock and unlock are events too. The synchronization order
  is on the volatile accesses and the lock events of the blocks that are not inside a block of
  the same monitor. A run in which a thread never finishes (it waits for a monitor, or joins a
  thread that waits) is not an execution and is not reported.
- An update (a successful compare-and-exchange) may read a happens-before-earlier write. The
  happens-before consistency check exempts the update itself from the writes that may not lie
  between a read and its source.
