# Configuration for JUnit tests

Runnable example, from JMC's own tests (`core/src/test/java/org/mpi_sws/jmc/checker/JmcExampleTest.java`):

```java
@JmcCheckConfiguration(numIterations = 10, strategy = "random")   // the class default
public class JmcExampleTest {
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random", debug = false)   // wins for this method
    public void testRandomCorrectCounter() {
        CorrectCounter.main(new String[0]);
    }
}
```

```bash
./gradlew :core:test --tests org.mpi_sws.jmc.checker.JmcExampleTest.testRandomCorrectCounter
```

A method with `@JmcCheck` or `@JmcCheckConfiguration` is a JMC test. `@JmcCheckConfiguration` on a class makes a test of
every method, also an inherited one, that is not private, not static, has no parameters and returns `void`, public
helper methods included, and of every method with another JMC annotation for tests, such as `@JmcTimeout`. `@JmcCheck`
alone on a class makes no test of its methods. An annotated method that is static or has parameters is reported as a
failed test, and so is a class with one of the two annotations but without a test.

Earlier, `@JmcCheckConfiguration` on a class ran every method of the class, also one that is private or returns a value;
such a method is now a test only with an annotation of its own, and a warning in the log names the methods that are left
out because they return a value, other than getters of a field (in Scala, give a test the result type `Unit`). A scan of
a package or of a class path finds only classes that have one of the two annotations on the class. Gradle does not run
the tests of non-static inner classes. An abstract class that has tests and is itself selected fails.

If a class has a method with the name and parameters of an inherited test that it does not override, the name of the
inherited test begins with its declaring class, as in `a.Base.same`. An annotated default method of an interface is not
run if a superclass replaces it by a method that is no test; a warning in the log names it.

`@JmcCheckConfiguration` (method or class; the method's wins) sets the exploration:

| Parameter | Default | Meaning |
|---|---|---|
| `strategy` | `"random"` | `random`, `pct`, `fair-pct`, `trust`, the estimation strategies `testor`, `pestor`, `fj-pestor`, `trust-estimation`, `wg-trust-estimation`, `abs-dag-estimation`, and `mp-random`, `must`, `mp-state` for message-passing programs |
| `numIterations` | `100` | the most iterations explored |
| `timeout` | `-1` | in milliseconds; `-1` for none |
| `seed` | `0` | `0` takes a fresh seed from the clock |
| `solver` | `"off"` | for concolic exploration with `trust`: `z3`, `cvc5`, `cvc4`, `mathsat5`, `yices2`, `princess` (the solver must support bit-vectors and several provers at a time; only `z3` comes with JMC) |
| `schedulingPolicy` | `RANDOM` | `RANDOM`, `FIFO` or `LIFO` |
| `bugDepth` | `3` | for `pct` |
| `pctFairBound` | `0` | for `fair-pct` |
| `budget` | `2` | for the estimation strategies |
| `debug` | `false` | record the execution graphs and the exploration log |
| `reportPath` | `"build/test-results/jmc-report"` | where the report and replay files are written |

`@JmcTimeout(value, unit)` (unit defaults to seconds) bounds the exploration by time. A test with `@JmcCheck` but no
`@JmcCheckConfiguration` has no iteration bound and must carry `@JmcTimeout`, or it fails with "Either numIterations
or timeout must be set".

Other annotations: `@JmcExpectExecutions(n)` (the expected number of completed, non-blocked executions),
`@JmcExpectAssertionFailure`, `@JmcReplay` (replay the saved failing schedule under `trust`, or
run the check again with its seed under `random` and the like), `@JmcIgnoreInstrumentation` (on a class: do not instrument it), `@JmcTrustStrategy` (trust's own options) and `@JmcMeasureGraphCoverage` (applied only
together with `@JmcTrustStrategy`).
