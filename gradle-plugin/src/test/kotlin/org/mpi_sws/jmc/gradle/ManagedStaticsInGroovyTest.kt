package org.mpi_sws.jmc.gradle

import groovy.lang.GroovyShell
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * `managedStatics` set by Groovy code, as in a build file `build.gradle`.
 *
 * Groovy turns any value into a Boolean if a property has this type, and every text that is not empty into `true`.
 * So `managedStatics = "off"` must be an error; otherwise it would turn the option on.
 */
class ManagedStaticsInGroovyTest {

    private val extension = JmcExtension()

    private fun args(): List<String> = JmcPlugin().buildAgentArgs(extension, File("jmc.jar"))

    /** Runs a Groovy script in which `jmc` is the extension. */
    private fun groovy(script: String) {
        GroovyShell().apply { setVariable("jmc", extension) }.evaluate(script)
    }

    /**
     * Checks that [script] ends in an error that says what to write, and that no agent argument comes from it.
     * The error may come from the assignment or when the arguments are built, and Groovy may wrap it.
     */
    private fun assertRefused(script: String) {
        val error = assertThrows(Throwable::class.java) {
            groovy(script)
            args()
        }
        val messages = generateSequence(error) { it.cause }.take(20).map { it.message.orEmpty() }.toList()
        assertTrue(
            messages.any { message ->
                listOf("managedStatics", "true", "false", "without quotes").all { it in message }
            },
            "No message names the property and says to write true or false without quotes: $messages",
        )
        val given = runCatching { args() }.getOrDefault(emptyList())
        assertTrue(given.none { it.contains("managedStatics", ignoreCase = true) }, "Passed on: $given")
    }

    @Test
    fun theTextOffIsRefused() = assertRefused("jmc.managedStatics = 'off'")

    @Test
    fun theTextFalseIsRefused() = assertRefused("jmc.managedStatics = 'false'")

    @Test
    fun theTextTrueIsRefused() = assertRefused("jmc.managedStatics = 'true'")

    @Test
    fun theTextOnIsRefused() = assertRefused("jmc.managedStatics = 'on'")

    /** The only text that Groovy turns into `false`. */
    @Test
    fun theEmptyTextIsRefused() = assertRefused("jmc.managedStatics = ''")

    /** Such a text is a GString in Groovy, not a String. */
    @Test
    fun aTextWithAPlaceholderIsRefused() =
        assertRefused("def value = 'off'; jmc.managedStatics = \"\${value}\"")

    @Test
    fun trueGivesOn() {
        groovy("jmc.managedStatics = true")
        assertEquals(listOf("jmcRuntimeJarPath=jmc.jar", "jmcManagedStatics=on"), args())
    }

    @Test
    fun falseGivesOff() {
        groovy("jmc.managedStatics = false")
        assertEquals(listOf("jmcRuntimeJarPath=jmc.jar", "jmcManagedStatics=off"), args())
    }
}
