package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * {@code TrieMap} is refused by name if the agent does not instrument it or a class of its nodes, since
 * a check would not see the order of its operations. With all of them instrumented, the list for Java
 * refuses what it uses. The strategy does not matter, whether random, pct or trust: the refusal comes
 * before any event. The classes are those of {@link ScalaClassFiles}.
 */
class ScalaTrieMapTest {

    private static final String NAME = "scala.collection.concurrent.TrieMap";

    /** The operations that read or write the content, with the number of methods of that name. */
    private static final Map<String, Integer> OPERATIONS = new LinkedHashMap<>();

    static {
        for (String name :
                new String[] {
                    "get", "apply", "lookup", "put", "update", "addOne", "subtractOne",
                    "putIfAbsent", "getOrElseUpdate", "size", "isEmpty", "iterator", "values",
                    "keySet", "view", "snapshot", "readOnlySnapshot", "clear"
                }) {
            OPERATIONS.put(name, 1);
        }
        OPERATIONS.put("remove", 2);
        OPERATIONS.put("replace", 2);
    }

    /**
     * The settings in which the class or a class of its nodes is not instrumented. An option is a
     * prefix, so {@code INode} covers {@code INodeBase} too, and only the packages can leave out
     * {@code INode} alone.
     */
    static Stream<String> leftOut() {
        String program = "instrumentingPackages=com.example";
        String mutable = program + ";scala.collection.mutable.";
        String on = program + ",scalaLibrary=true";
        String map = program + ";scala.collection.concurrent.TrieMap";
        String base = ";scala.collection.concurrent.INodeBase";
        String main = ";scala.collection.concurrent.MainNode";
        String statics = ",jmcManagedStatics=on";
        return Stream.of(
                program,
                program + ",scalaLibrary=false",
                "debug=false",
                "scalaLibrary=false",
                mutable,
                mutable + ",scalaLibrary=false",
                "instrumentingPackages=scala.concurrent.",
                on + ",excludedPackages=scala",
                on + ",excludedPackages=scala.collection.",
                on + ",excludedPackages=scala.collection.concurrent",
                on + ",excludedPackages=scala.collection.concurrent.TrieMap",
                program + statics,
                mutable + statics,
                on + ",excludedPackages=scala.collection.concurrent" + statics,
                on + ",excludedPackages=scala.collection.concurrent.INodeBase",
                on + ",excludedPackages=scala.collection.concurrent.INode",
                on + ",excludedPackages=scala.collection.concurrent.MainNode",
                on + ",excludedPackages=scala.collection.concurrent.MainNode" + statics,
                map,
                map + statics,
                map + base + main);
    }

    /** The ways to create a map. */
    private static Map<String, Callable<?>> creations(ScalaClassFiles library) throws Exception {
        Map<String, Callable<?>> calls = new LinkedHashMap<>();
        calls.put("new", () -> library.make(ScalaClassFiles.TRIE_MAP));
        for (Constructor<?> constructor :
                library.type(ScalaClassFiles.TRIE_MAP).getConstructors()) {
            if (constructor.getParameterCount() == 2) {
                calls.put("new with a hashing", () -> constructor.newInstance(null, null));
            }
        }
        Object companion = library.make(ScalaClassFiles.TRIE_MAP_OBJECT);
        for (String name : new String[] {"empty", "apply", "from", "newBuilder"}) {
            var found = ScalaClassFiles.calls(companion, name);
            assertEquals(1, found.size(), name);
            calls.put(name, found.get(0));
        }
        assertEquals(6, calls.size(), calls.keySet().toString());
        return calls;
    }

    /** The operations on a map that is made here, outside a check. */
    private static Map<String, Callable<?>> operations(ScalaClassFiles library) throws Exception {
        Object map = library.make(ScalaClassFiles.TRIE_MAP);
        Map<String, Callable<?>> calls = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> operation : OPERATIONS.entrySet()) {
            var found = ScalaClassFiles.calls(map, operation.getKey());
            assertEquals(operation.getValue(), found.size(), operation.getKey());
            for (int i = 0; i < found.size(); i++) {
                calls.put(operation.getKey() + " " + i, found.get(i));
            }
        }
        return calls;
    }

    /** The operations on an iterator that is made here, outside a check. */
    private static Map<String, Callable<?>> iterations(ScalaClassFiles library) throws Exception {
        Object iterator = library.make(ScalaClassFiles.TRIE_MAP_ITERATOR);
        Map<String, Callable<?>> calls = new LinkedHashMap<>();
        for (String name : new String[] {"hasNext", "next", "subdivide"}) {
            var found = ScalaClassFiles.calls(iterator, name);
            assertEquals(1, found.size(), name);
            calls.put(name + " of the iterator", found.get(0));
        }
        return calls;
    }

    /** Refused by the name of the map before its content is touched, and as before outside a check. */
    private static void refused(Map<String, Callable<?>> calls) throws Exception {
        for (Map.Entry<String, Callable<?>> entry : calls.entrySet()) {
            String place = entry.getKey();
            int before = ScalaClassFiles.count();
            Throwable thrown = ScalaClassFiles.thrownInACheck(entry.getValue());
            assertNotNull(thrown, "not refused: " + place);
            assertEquals(
                    JmcUnsupportedFeatureException.class,
                    thrown.getClass(),
                    place + ": " + thrown);
            String message = thrown.getMessage();
            assertTrue(message.startsWith("not supported: "), message);
            assertTrue(message.contains(NAME), message);
            // With the library instrumented the map is refused too, so the text must not advise it.
            assertFalse(message.contains("scalaLibrary"), message);
            assertFalse(message.contains("not instrumented"), message);
            assertEquals(before, ScalaClassFiles.count(), place + ": the library has gone on");
            entry.getValue().call();
            assertTrue(ScalaClassFiles.count() > before, place + " outside a check");
        }
    }

    @ParameterizedTest
    @MethodSource("leftOut")
    void createdInACheck(String options) throws Exception {
        refused(creations(new ScalaClassFiles(options)));
    }

    @ParameterizedTest
    @MethodSource("leftOut")
    void madeBeforeTheCheck(String options) throws Exception {
        refused(operations(new ScalaClassFiles(options)));
    }

    @ParameterizedTest
    @MethodSource("leftOut")
    void iteratorMadeBeforeTheCheck(String options) throws Exception {
        refused(iterations(new ScalaClassFiles(options)));
    }

    /** Refused by the list for Java, as without the refusal by name. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true",
                "scalaLibrary=true",
                "instrumentingPackages=com.example;scala.collection.concurrent.",
                "instrumentingPackages=com.example;scala.collection.concurrent.TrieMap;"
                        + "scala.collection.concurrent.INode;scala.collection.concurrent.MainNode",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent.",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on"
            })
    void ifItIsInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        for (Map.Entry<String, Callable<?>> entry : creations(library).entrySet()) {
            int before = ScalaClassFiles.count();
            Throwable thrown = ScalaClassFiles.thrownInACheck(entry.getValue());
            assertNotNull(thrown, "not refused: " + entry.getKey());
            assertEquals(JmcUnsupportedFeatureException.class, thrown.getClass(), thrown.toString());
            assertTrue(
                    thrown.getMessage()
                            .startsWith(
                                    "not supported: java.util.concurrent.atomic."
                                            + "AtomicReferenceFieldUpdater.newUpdater"),
                    thrown.getMessage());
            assertEquals(before, ScalaClassFiles.count(), entry.getKey());
        }
        // The model has no updater in its operations, so nothing refuses them.
        Map<String, Callable<?>> others = operations(library);
        others.putAll(iterations(library));
        for (Map.Entry<String, Callable<?>> entry : others.entrySet()) {
            int before = ScalaClassFiles.count();
            assertNull(ScalaClassFiles.thrownInACheck(entry.getValue()), entry.getKey());
            assertEquals(before + 1, ScalaClassFiles.count(), entry.getKey());
        }
    }
}
