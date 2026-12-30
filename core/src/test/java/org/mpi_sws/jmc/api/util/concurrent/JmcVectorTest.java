package org.mpi_sws.jmc.api.util.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.ListIterator;
import java.util.Random;
import java.util.Stack;
import java.util.Vector;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The replacements of Vector and Stack, outside a check. */
public class JmcVectorTest {

    /** The replacement must not inherit a method that would work on the superclass's own, empty vector. */
    @Test
    public void everyPublicMethodIsOverridden() {
        List<String> inherited = new ArrayList<>();
        for (Class<?> type : List.of(JmcVector.class, JmcStack.class)) {
            for (Method method : type.getMethods()) {
                if (method.getDeclaringClass() != type
                        && method.getDeclaringClass() != Object.class
                        && !Modifier.isStatic(method.getModifiers())) {
                    inherited.add(type.getSimpleName() + ": " + method);
                }
            }
        }
        assertEquals(List.of(), inherited);
    }

    /** The result of a call, or its exception with the message. */
    private static Object result(Supplier<Object> call) {
        try {
            return Arrays.asList("returns", call.get());
        } catch (RuntimeException e) {
            return e.toString();
        }
    }

    /** After many failures of a call, compiled code throws an exception without a message. */
    private static boolean isWithoutMessage(Object result) {
        return result.equals("java.lang.ArrayIndexOutOfBoundsException")
                || result.equals("java.lang.NullPointerException");
    }

    private static Object done(Runnable call) {
        call.run();
        return "done";
    }

    private static Object call(Vector<Integer> v, int op, int i, Integer e) {
        List<Integer> two = Arrays.asList(e, i);
        return switch (op) {
            case 0 -> v.size() + " " + v.isEmpty();
            case 1 -> v.contains(e);
            case 2 -> v.indexOf(e) + " " + v.indexOf(e, Math.max(i, 0));
            case 3 -> v.indexOf(e, i);
            case 4 -> v.lastIndexOf(e);
            case 5 -> v.lastIndexOf(e, i);
            case 6 -> new ArrayList<>((Vector<?>) v.clone());
            case 7 -> Arrays.asList(v.toArray());
            case 8 -> Arrays.asList(v.toArray(new Integer[2]));
            case 9 -> Arrays.asList(v.toArray(Integer[]::new));
            case 10 -> v.get(i);
            case 11 -> v.elementAt(i);
            case 12 -> v.firstElement() + " " + v.lastElement();
            case 13 -> v.set(i, e);
            case 14 -> done(() -> v.setElementAt(e, i));
            case 15, 16, 17 -> v.add(e);
            case 18 -> done(() -> v.addElement(e));
            case 19 -> done(() -> v.add(i, e));
            case 20 -> done(() -> v.insertElementAt(e, i));
            case 21 -> v.remove(i);
            case 22 -> v.remove(e);
            case 23 -> done(() -> v.removeElementAt(i));
            case 24 -> v.removeElement(e);
            case 25 -> v.containsAll(two);
            case 26 -> v.removeAll(two);
            case 27 -> v.retainAll(Arrays.asList(e, i, 0, 1, 2));
            case 28 -> v.removeIf(x -> x == null || x == i);
            case 29 -> v.addAll(two);
            case 30 -> v.addAll(i, two);
            case 31 -> v.addAll(i, List.of());
            case 32 -> done(() -> v.replaceAll(x -> x + 1));
            case 33 -> done(() -> v.sort(Comparator.nullsFirst(Comparator.naturalOrder())));
            case 34 -> v.toString() + v.hashCode();
            case 35 -> v.equals(two) + " " + v.equals(new ArrayList<>(v)) + " " + v.equals(v);
            case 36 -> done(() -> v.setSize(i));
            case 37 -> done(v::trimToSize);
            case 38 -> done(() -> v.ensureCapacity(2 * i));
            case 39 -> v.stream().filter(x -> x != null).mapToInt(x -> x).sum();
            case 40 -> Collections.list(v.elements());
            case 41 -> {
                ListIterator<Integer> it = v.listIterator(i);
                Integer first = it.next();
                it.set(e);
                it.add(i);
                it.previous();
                it.remove();
                yield first + " " + it.nextIndex() + " " + it.hasNext();
            }
            case 42 -> {
                Integer[] target = new Integer[6];
                v.copyInto(target);
                yield Arrays.asList(target);
            }
            case 43 -> {
                // the iterator fails if there is an element
                for (Integer x : v) {
                    v.add(x);
                }
                yield "empty";
            }
            case 44 -> {
                v.forEach(x -> v.remove(0));
                yield "empty";
            }
            default -> {
                if (v.size() > 12) {
                    v.clear();
                }
                yield 0;
            }
        };
    }

    private static void compare(Vector<Integer> found, Vector<Integer> expected, long seed) {
        Random random = new Random(seed);
        for (int n = 0; n < 3000; n++) {
            int op = random.nextInt(48);
            int i = random.nextInt(8) - 1;
            Integer e = random.nextInt(20) == 0 ? null : (Integer) random.nextInt(5);
            String name = "call " + n + ", op " + op + "(" + i + ", " + e + ")";
            Object jdk = result(() -> call(expected, op, i, e));
            Object jmc = result(() -> call(found, op, i, e));
            if (isWithoutMessage(jdk) || isWithoutMessage(jmc)) {
                assertEquals(jdk.toString().split(":")[0], jmc.toString().split(":")[0], name);
            } else {
                assertEquals(jdk, jmc, name);
            }
            assertEquals(expected.toString(), found.toString(), name);
            assertEquals(expected.capacity(), found.capacity(), name);
        }
    }

    /** Every call gives the same result, or exception, as on the JDK's class. */
    @Test
    public void sameResultsAsTheJdk() {
        for (long seed = 0; seed < 10; seed++) {
            compare(new JmcVector<>(), new Vector<>(), seed);
            compare(new JmcVector<>(2, 3), new Vector<>(2, 3), seed);
            compare(new JmcVector<>(List.of(3, 1)), new Vector<>(List.of(3, 1)), seed);
            compare(new JmcStack<>(), new Stack<>(), seed);
        }
    }

    /** Copies into arrays that are too short, or cannot hold an element. */
    @Test
    public void copyingFailsAsInTheJdk() {
        List<Object> results = new ArrayList<>();
        for (Vector<Object> vector : List.of(new Vector<Object>(), new JmcVector<Object>())) {
            vector.addAll(List.of(1, "a", 2));
            Integer[] copied = new Integer[3];
            Integer[] filled = new Integer[4];
            results.add(
                    Arrays.asList(
                            result(() -> done(() -> vector.copyInto(new Object[2]))),
                            result(() -> done(() -> vector.copyInto(copied))),
                            result(() -> vector.toArray(filled)),
                            result(() -> vector.toArray(new Integer[0])),
                            Arrays.asList(copied),
                            Arrays.asList(filled)));
        }
        assertEquals(results.get(0), results.get(1));
    }

    @Test
    public void callsOfAStack() {
        List<Object> results = new ArrayList<>();
        for (Stack<Integer> stack : List.of(new Stack<Integer>(), new JmcStack<Integer>())) {
            results.add(
                    Arrays.asList(
                            result(stack::pop),
                            result(stack::peek),
                            stack.push(1),
                            stack.push(2),
                            stack.search(1),
                            stack.search(3),
                            stack.peek(),
                            stack.pop(),
                            stack.empty(),
                            stack.pop(),
                            stack.empty()));
        }
        assertEquals(results.get(0), results.get(1));
    }
}
