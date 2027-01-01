package org.mpi_sws.jmc.gradle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The agent arguments that the plugin builds from the `jmc` block, above all those of `managedStatics`.
 *
 * The expected lists are written by hand. They hold every argument in its order, so that a change of another
 * argument fails here too. Only the place of `jmcManagedStatics` among the others is free: the agent reads its
 * options by name.
 */
class BuildAgentArgsTest {

    private fun argsOf(configure: JmcExtension.() -> Unit): List<String> =
        JmcPlugin().buildAgentArgs(JmcExtension().apply(configure), File("jmc.jar"))

    /** Checks that [args] has [managedStatics] exactly once and, without it, is the list [others]. */
    private fun assertArgs(managedStatics: String, others: List<String>, args: List<String>) {
        val (given, rest) = args.partition { it.contains("managedStatics", ignoreCase = true) }
        assertEquals(listOf(managedStatics), given)
        assertEquals(others, rest)
    }

    /** Sets every property that has an argument, except `managedStatics`. */
    private fun JmcExtension.setAllOthers() {
        debug = true
        debugPath = "out/classes"
        instrumentingPackage = listOf("com.example.a", "com.example.b")
        excludedPackages = listOf("com.example.a.x", "com.example.b.y")
        instrumentationLevel = "sync_points_only"
        scalaLibrary = true
        arrayElements = false
    }

    /** The arguments for [setAllOthers]: the order is that of the method, and packages are joined by semicolons. */
    private val allOthers = listOf(
        "jmcRuntimeJarPath=jmc.jar",
        "debug",
        "debugSavePath=out/classes",
        "instrumentingPackages=com.example.a;com.example.b",
        "excludedPackages=com.example.a.x;com.example.b.y",
        "instrumentationLevel=sync_points_only",
        "scalaLibrary=true",
        "arrayElements=false",
    )

    /** The path of the library is the only argument that is always there. */
    private val noOthers = listOf("jmcRuntimeJarPath=jmc.jar")

    // Not set: nothing about it is passed on, and the default of the agent counts.

    @Test
    fun notSetGivesNoArgument() {
        assertFalse(JmcExtension().managedStatics)
        assertEquals(noOthers, argsOf {})
    }

    @Test
    fun notSetLeavesTheOtherArgumentsAsTheyWere() {
        assertEquals(allOthers, argsOf { setAllOthers() })
    }

    /** Reading the property must not count as setting it. */
    @Test
    fun readingItGivesNoArgument() {
        assertEquals(noOthers, argsOf { assertFalse(managedStatics) })
    }

    // Set: the agent takes only "on" and "off", not "true" and "false".

    @Test
    fun trueGivesOn() {
        assertArgs("jmcManagedStatics=on", noOthers, argsOf { managedStatics = true })
    }

    /** `false` is also the default, but written in the build script it is passed on. */
    @Test
    fun falseGivesOff() {
        assertArgs("jmcManagedStatics=off", noOthers, argsOf { managedStatics = false })
    }

    /** The last value counts, and there is one argument, not two. */
    @Test
    fun theLastValueCounts() {
        assertArgs(
            "jmcManagedStatics=off",
            noOthers,
            argsOf {
                managedStatics = true
                managedStatics = false
            },
        )
    }

    @Test
    fun trueTogetherWithAllOthers() {
        assertArgs(
            "jmcManagedStatics=on",
            allOthers,
            argsOf {
                setAllOthers()
                managedStatics = true
            },
        )
    }

    /** Set before the others here: the order in the build script does not matter. */
    @Test
    fun falseTogetherWithAllOthers() {
        assertArgs(
            "jmcManagedStatics=off",
            allOthers,
            argsOf {
                managedStatics = false
                setAllOthers()
            },
        )
    }

    // managedStatics and scalaLibrary each remember whether they are set; one must not count for the other.

    @Test
    fun scalaLibraryAloneDoesNotSetManagedStatics() {
        assertEquals(listOf("jmcRuntimeJarPath=jmc.jar", "scalaLibrary=false"), argsOf { scalaLibrary = false })
    }

    @Test
    fun oppositeValuesOfManagedStaticsAndScalaLibrary() {
        assertArgs(
            "jmcManagedStatics=on",
            listOf("jmcRuntimeJarPath=jmc.jar", "scalaLibrary=false"),
            argsOf {
                managedStatics = true
                scalaLibrary = false
            },
        )
    }
}
