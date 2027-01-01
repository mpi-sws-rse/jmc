package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * {@code TrieMap} is refused by name under every option of the agent, whether the library is
 * instrumented, left out or instrumented in part. The strategy does not matter, whether random, pct or
 * trust: the refusal comes before any event. The classes are those of {@link ScalaClassFiles}.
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
        for (String name : new String[] {"hasNext", "next", "advance", "subdivide"}) {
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
            assertTrue(message.startsWith("not supported: " + NAME), message);
            // No option makes the map usable in a check, so the text must not advise one.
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

    /**
     * The settings in which the map and the classes {@code INodeBase}, {@code INode} and {@code
     * MainNode} are instrumented. In the one that names only {@code TrieMap}, {@code INode} and {@code
     * MainNode}, the classes of the package that do not start with one of these names, such as {@code
     * CNodeBase}, are not. The last one names every class of the package; a prefix covers the companion
     * object and the nested classes too.
     */
    static Stream<String> instrumented() {
        String program = "instrumentingPackages=com.example";
        String everyClass =
                Stream.of(
                                "BasicNode",
                                "CNode",
                                "CNodeBase",
                                "FailedNode",
                                "Gen",
                                "INode",
                                "INodeBase",
                                "KVNode",
                                "LNode",
                                "MainNode",
                                "Map",
                                "RDCSS_Descriptor",
                                "SNode",
                                "TNode",
                                "TrieMap",
                                "TrieMapIterator",
                                "TrieMapSerializationEnd")
                        .map(name -> ";scala.collection.concurrent." + name)
                        .collect(Collectors.joining());
        return Stream.of(
                program + ",scalaLibrary=true",
                "scalaLibrary=true",
                program + ";scala.collection.concurrent.",
                program
                        + ";scala.collection.concurrent.TrieMap;scala.collection.concurrent.INode"
                        + ";scala.collection.concurrent.MainNode",
                program + ",scalaLibrary=true,excludedPackages=scala.concurrent.",
                program + ",scalaLibrary=true,jmcManagedStatics=on",
                program + everyClass);
    }

    /** The same refusals, and by name too, not by the list for Java. */
    @ParameterizedTest
    @MethodSource("instrumented")
    void ifItIsInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        refused(creations(library));
        refused(operations(library));
        refused(iterations(library));
    }
}
