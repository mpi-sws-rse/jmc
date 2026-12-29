package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.opentest4j.TestAbortedException;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;

/**
 * Marks a test of {@code mp-state} or {@code must} whose program uses a class with static state, and says what the
 * test meets in a JVM whose agent initializes classes at their first use in every execution ({@code
 * jmcManagedStatics=on}).
 *
 * <p>That way of initializing classes is written for four strategies: {@code random}, {@code pct}, {@code fair-pct}
 * and {@code trust}. Under every other strategy the first use of a class inside a check ends the check with "class C
 * is initialized at its first use, not supported by this strategy", and {@code mp-state} and {@code must} are among
 * them. So with the option on, a test with this annotation must fail, and its failure must carry that refusal for
 * the class named here; with the option off the test runs as it is written. A test that passes with the option on is
 * reported as a failure, so that the annotation is taken away on the day the strategy of the test is supported.
 *
 * <p>The same holds for the other refusal that this way of initializing classes makes, under every strategy: an
 * interface with a field that is not a constant ({@link #INTERFACE_FIELD}). A test whose program uses such an
 * interface names that refusal in {@link #refusal()}.
 *
 * <p>The refusal is looked for in the messages of the failure and of its causes: the tests compare the outcome of a
 * check with what they expect, and the message of a failed comparison holds the outcome.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(RefusedAtFirstUse.Interceptor.class)
public @interface RefusedAtFirstUse {

    /** The end of the refusal of a class under a strategy for which first-use initialization is not written. */
    String STRATEGY = " is initialized at its first use, not supported by this strategy";

    /** The end of the refusal of an interface that has a field with an initial value that is computed. */
    String INTERFACE_FIELD = " is an interface with a field that is not a constant";

    /**
     * The class that is refused, by its name inside the test class ({@code "Counter"} for {@code Test$Counter}), or
     * empty where the compiler names it (the class of a {@code switch} over an enum, say): then any class nested in
     * the test class will do.
     */
    String value() default "";

    /** The text that follows the name of the class in the refusal: {@link #STRATEGY} or {@link #INTERFACE_FIELD}. */
    String refusal() default STRATEGY;

    /** Runs the test and, with the option on, turns the expected refusal into a pass and a pass into a failure. */
    @JmcIgnoreInstrumentation
    final class Interceptor implements InvocationInterceptor {

        /** True if this JVM's agent initializes classes at their first use in every execution. */
        static boolean optionIsOn() {
            return "on".equals(System.getProperty("jmc.managedStatics"));
        }

        @Override
        public void interceptTestMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> context,
                ExtensionContext extension) throws Throwable {
            intercept(invocation, context);
        }

        @Override
        public void interceptTestTemplateMethod(Invocation<Void> invocation,
                ReflectiveInvocationContext<Method> context, ExtensionContext extension) throws Throwable {
            intercept(invocation, context);
        }

        private static void intercept(Invocation<Void> invocation, ReflectiveInvocationContext<Method> context)
                throws Throwable {
            if (!optionIsOn()) {
                invocation.proceed();
                return;
            }
            Method test = context.getExecutable();
            RefusedAtFirstUse expected = test.getAnnotation(RefusedAtFirstUse.class);
            String nested = expected.value();
            String refusal = expected.refusal();
            String wanted = "class " + test.getDeclaringClass().getName() + "$" + nested;
            Throwable failure = null;
            try {
                invocation.proceed();
            } catch (TestAbortedException skipped) {
                // An assumption of the test does not hold: the test is skipped, with the option on as without it.
                throw skipped;
            } catch (Throwable t) {
                failure = t;
            }
            if (failure == null) {
                fail(test.getName() + " passes with classes initialized at their first use: the refusal \"" + refusal
                        + "\" seems to be gone, take the annotation away");
            }
            StringBuilder messages = new StringBuilder();
            for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
                messages.append(t.getMessage()).append('\n');
            }
            String all = messages.toString();
            boolean found = false;
            for (int at = all.indexOf(wanted); at >= 0 && !found; at = all.indexOf(wanted, at + 1)) {
                int end = all.indexOf(refusal, at);
                // The name runs to the refusal without a blank: with an empty value, the rest of the name is free.
                found = end >= 0 && all.substring(at + wanted.length(), end).indexOf(' ') < 0
                        && (nested.isEmpty() || end == at + wanted.length());
            }
            assertTrue(found, "expected the refusal \"" + wanted + (nested.isEmpty() ? "..." : "") + refusal
                    + "\", but the test failed with: " + all);
        }
    }
}
