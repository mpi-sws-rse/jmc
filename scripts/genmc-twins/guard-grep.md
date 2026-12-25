# guard-grep.py: the grep gate for code run inside a scheduling step

## Purpose

A scheduling step runs on the program thread that yields, under the scheduler's lock. Inside the
step the `must` strategy runs program code: the receive guards it evaluates, the methods of
message classes (accessors, canonical constructors, `equals`, `hashCode`, `toString`) that its
thread-id mapping and its logs call, and the methods of program exceptions that a guard throws.
Such code must not wait, take locks, depend on which thread runs it, do I/O, or call the JMC API.
`guard-grep.py` is a text scan that lists every place in that code where one of these could
happen, so that each place is judged by a person before a program is run under `must`.

The scan over-approximates (calls are followed by name). An empty result is the goal; a hit is a
place to read, not a verdict.

## Running it on a new Must program

The program's sources may live outside the repository. Give the repository root and one
`--extra` per source directory of the program:

```
python3 -I scripts/genmc-twins/guard-grep.py <repository-root> \
    --extra <program>/java --tsv hits.tsv > hits.txt
```

- Standard output: one line per hit, then the fixture results and one `TREE` line per source tree
  (guard spans, message classes, exception classes found). Check that the program's tree is
  listed with the guard spans and message classes you expect; a tree with none was not parsed as
  you think.
- Standard error: the counts per section and per token class.
- `--tsv hits.tsv`: one row per distinct hit line, with the token classes, the shortest chain from
  its origin, the number of origins and of source trees, and every origin. Judge rows, not
  instances.
- Exit status 1 if a planted fixture (`core/src/test/java/org/mpi_sws/jmc/guardgate/`) has no hit:
  the scan has lost a path and its result is void.
- `--sanity` runs the same parse with a pattern for harmless code (counters, list appends, throws),
  to show that the parser reaches the bodies it should.

Only the hits whose origin or reached body lies in the new program's tree are new; the rest are
those of the repository and of the other `--extra` trees.

## Token classes

| class | tokens (comments and string literals are blanked first) |
|---|---|
| thread-state | `getState(`, `WAITING`, `isAlive`, `isInterrupted`, `join(` |
| thread-identity | `currentThread`, `ThreadLocal`, `Thread` |
| monitor-lock | `synchronized`, `wait`, `notify`, `Lock` names, `lock(`, `tryLock`, `lockInterruptibly`, `Condition`, `await` |
| blocking | `sleep`, `park`, `take`, `put`, `offer`, `poll`, `get(` (any receiver), `acquire`, `exchange`, latches, semaphores, barriers, `BlockingQueue`, `waitFor`, `onSpinWait` |
| io | `java.io`, `java.nio`, `File`, `Files`, `Path`, sockets, streams, readers, writers, `System.out`/`err`/`in`, `URL`, `HttpClient` |
| jmc-concurrency | `Channel`, `Monitors`, `MpProcess`, `Nondet`, `JmcRuntime`, `JmcRuntimeUtils`, `JmcAssert`, `java.util.concurrent`, `Atomic*`, the mutators of the JDK atomics and adders (`incrementAndGet`, `getAndSet`, `compareAndSet`, `accumulateAndGet`, `updateAndGet`, `lazySet`, ..., `.increment()`, `.decrement()`, `.accumulate(`; a program method of one of these names matches too) |

The exact patterns are `CLASSES` in the script; the reach rules are in its module docstring.

## What the scan follows, and what it lists instead

- Message classes include the types of their record components, and for an interface-typed
  component every subtype at any depth (sub-interfaces and their implementers) that can see its
  direct supertype.
- Calls are followed by name to a fixed point: `m(...)` to the enclosing types and their
  supertypes, `Type.m(...)` and `new Type(...)` to that type, and `expr.m(...)` (receiver type not
  known) to the methods `m` of the same file, the same program (its package; for an `--extra`
  tree, the whole tree) and the message and exception types of the same tree.
- A program's call into JMC's own API and runtime classes (`org/mpi_sws/jmc/api/`,
  `org/mpi_sws/jmc/runtime/`, for example `JmcAssert`, `JmcRuntimeUtils`, `Channel`, `MpThread`)
  is followed as project source, and calls from there are followed within those packages.
- Calls that are not followed are listed with their call sites, so that each one can be judged:
  - `LIBRARY <Type.m> ... at <sites>`: a callee in another JMC package (strategies, checker);
  - `CROSS-TREE <Type.m> ... at <sites>`: a callee in another source tree;
  - `UNFOLLOWED <name> at <file:line> (<n> candidates not followed, <k> of a type the caller can
    name (+): <files>)`: an `expr.m` call whose candidates lie outside the followed files. A
    candidate marked `+` is of a type whose name appears in the caller's file (or a supertype
    declaring `m`, or a subtype). The mark is a hint, not a proof; read the receiver. A site with
    `k` = 0 often calls an implicit record accessor or a JDK method, but it is not proved:
    - a `-` candidate can be the callee when the receiver's type is not written in the caller's
      file: a chained call (`a.b().m()`), a `var`, a field inherited from a class of another
      file, a lambda parameter of an inferred type;
    - a receiver typed by a JDK interface (`Comparable`, `Iterator`, `Runnable`, ...) can hold any
      project implementer.
- Not followed and not listed: an unqualified call `m(...)` that resolves through a static
  on-demand import (`import static T.*;`) of a project type (a single static import
  `import static T.m;` is followed); field reads (only calls are followed).
- JDK code is not scanned.

## Judging a hit

Read the source line and the chain, then put the hit in one class:

- **(a) textual false positive.** The token is not the operation: a type or record name (`Lock`
  as a message record, a class literal), a method of the program called `getState`, `join` of
  `String`, an import.
- **(b) not reachable from the strategy's step.** Show it: name the edge of the chain that does
  not exist in the program. Typical edges: a call matched by name to a method of another type
  (a record accessor `p.proposer()` matched to a method `proposer(...)` of the process class; a
  `Map.get` matched to a program method `get`); a field read taken for a call; a `Predicate` that
  is not a receive guard (a `Predicate<Process>` probe, a program's own `BiPredicate`); a guard
  that a unit test calls on its own thread, with no checker running.
- **(c) reachable and benign.** The code runs in the step but cannot wait or depend on the
  thread: a read of a map or list owned by the strategy or by the message, `Optional.get`, an enum
  lookup. Give the reason in one line.
- **(d) possibly real.** Everything else: the code can run in the step and can wait, take a
  lock, use the thread's identity, do I/O or call the JMC API. Such a hit needs a run under the
  scheduler as it is and as it was before, or a change to the program, before the program is used.

A guard that calls the JMC API is a program fault that `must` reports ("a guard must not throw or
call the JMC API"); such a hit stays in class (d) until a run shows that the fault is still
reported.
