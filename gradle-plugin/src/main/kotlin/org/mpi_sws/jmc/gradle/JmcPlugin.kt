package org.mpi_sws.jmc.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test

/**
 * Gradle plugin for applying the JMC agent to test tasks.
 *
 * Simple project usage (build.gradle.kts):
 * ```
 * plugins {
 *     id("org.mpi_sws.jmc.gradle") version "0.3.0"
 * }
 *
 * jmc {
 *     version = "0.3.0"
 *     instrumentingPackage = listOf("com.example.myapp")
 * }
 * ```
 *
 * Multi-project usage (root build.gradle / build.gradle.kts):
 * ```
 * plugins {
 *     id("org.mpi_sws.jmc.gradle") version "0.3.0"
 * }
 *
 * jmc {
 *     version = "0.3.0"
 *     target = ":iceberg-core"
 *     instrumentingPackage = listOf("org.apache.iceberg")
 *     excludedPackages = listOf("org.apache.iceberg.relocated")
 * }
 * ```
 *
 * The plugin creates a `jmcTest` task on the target project that runs only JMC tests,
 * leaving the regular `test` task unaffected. Run with:
 *   ./gradlew :iceberg-core:jmcTest --tests org.apache.iceberg.TestInMemoryCatalogJmc
 */
class JmcPlugin : Plugin<Project> {
    /**
     * Wires JMC into the applied Gradle build.
     *
     * Registers the `jmc { ... }` configuration [JmcExtension], then — inside
     * [Project.afterEvaluate], so the extension values are final — resolves the JMC agent and
     * library JARs (non-transitively, from Maven Local/Central), builds the `-javaagent` argument
     * via [buildAgentArgs], adds the library as a `testImplementation` dependency, and attaches the
     * agent to the relevant test task(s).
     *
     * Two modes are supported. In *simple* mode (empty [JmcExtension.testTask]) the agent is
     * attached to every [Test] task of the applied project. In *multi-project* mode
     * ([JmcExtension.target] and/or [JmcExtension.testTask]) it configures — creating it if needed —
     * a dedicated test task on the target subproject, leaving the regular `test` task unaffected.
     *
     * @param project the project this plugin is applied to.
     */
    override fun apply(project: Project) {
        val extension = project.extensions.create("jmc", JmcExtension::class.java)

        project.afterEvaluate {
            val agentDependency = "${extension.agentJar}:${extension.version}"
            val libraryDependency = "${extension.libraryJar}:${extension.version}"

            // Resolve JARs non-transitively to avoid conflicts with host project's
            // dependency management (e.g. Guava exclusions in Iceberg).
            if (project.repositories.isEmpty()) {
                project.repositories.mavenLocal()
                project.repositories.mavenCentral()
            }

            val agentJarFile = project.configurations.detachedConfiguration(
                project.dependencies.create(agentDependency)
            ).apply { isTransitive = false }.resolve().first()

            val libraryJarFile = project.configurations.detachedConfiguration(
                project.dependencies.create(libraryDependency)
            ).apply { isTransitive = false }.resolve().first()

            // Determine which project to configure
            val targetProject = if (extension.target.isEmpty()) {
                project
            } else {
                project.project(extension.target)
            }

            // Build the agent arg string
            val agentArgs = buildAgentArgs(extension, libraryJarFile)
            val agentArg = "-javaagent:$agentJarFile=${agentArgs.joinToString(",")}"

            val taskName = extension.testTask

            val configureTarget = {
                // Add the JMC library as a test dependency
                targetProject.dependencies.add("testImplementation", libraryDependency)

                if (taskName.isEmpty()) {
                    // No specific task — attach to all Test tasks (simple project mode)
                    targetProject.tasks.withType(Test::class.java).configureEach { testTask ->
                        testTask.doFirst { testTask.jvmArgs(agentArg) }
                    }
                } else {
                    // Create the task if it doesn't exist, then configure it
                    val jmcTask: Test = if (targetProject.tasks.findByName(taskName) == null) {
                        targetProject.tasks.create(taskName, Test::class.java) { t ->
                            t.description = "Runs tests with the JMC model checker agent attached."
                            t.group = "verification"
                            t.useJUnitPlatform()
                            // Inherit test classpath from the existing test source set
                            val testSourceSet = targetProject.extensions
                                .getByType(org.gradle.api.plugins.JavaPluginExtension::class.java)
                                .sourceSets.getByName("test")
                            t.testClassesDirs = testSourceSet.output.classesDirs
                            t.classpath = testSourceSet.runtimeClasspath
                        }
                    } else {
                        targetProject.tasks.named(taskName, Test::class.java).get()
                    }
                    jmcTask.doFirst { jmcTask.jvmArgs(agentArg) }
                }
            }

            if (targetProject === project) {
                configureTarget()
            } else {
                targetProject.afterEvaluate { configureTarget() }
            }
        }
    }

    /**
     * Builds the comma-separated token list appended to `-javaagent:<agentJar>=...`.
     *
     * Always emits `jmcRuntimeJarPath=<libraryJar>` so the agent can load the JMC runtime before
     * instrumentation; conditionally adds the `debug` flag with `debugSavePath`,
     * `instrumentingPackages` (semicolon-joined), `excludedPackages` (semicolon-joined),
     * `instrumentationLevel`, `scalaLibrary` if the build script sets it, `arrayElements=false`, and
     * `jmcManagedStatics` (`on` or `off`) if the build script sets `managedStatics`. These
     * keys are exactly those parsed by the agent's `AgentArgs` (see the Instrumentation docs), so
     * this method is the build-side counterpart of the agent's argument contract.
     *
     * @param extension the resolved `jmc { ... }` configuration.
     * @param libraryJarFile the resolved JMC library JAR (the runtime the agent must load).
     * @return the ordered list of agent-argument tokens.
     */
    internal fun buildAgentArgs(extension: JmcExtension, libraryJarFile: java.io.File): List<String> {
        val args = mutableListOf<String>()
        args.add("jmcRuntimeJarPath=$libraryJarFile")
        if (extension.debug) {
            args.add("debug")
            args.add("debugSavePath=${extension.debugPath}")
        }
        if (extension.instrumentingPackage.isNotEmpty()) {
            args.add("instrumentingPackages=${extension.instrumentingPackage.joinToString(";")}")
        }
        if (extension.excludedPackages.isNotEmpty()) {
            args.add("excludedPackages=${extension.excludedPackages.joinToString(";")}")
        }
        if (extension.instrumentationLevel != "full") {
            args.add("instrumentationLevel=${extension.instrumentationLevel}")
        }
        if (extension.scalaLibraryGiven) {
            args.add("scalaLibrary=${extension.scalaLibrary}")
        }
        if (!extension.arrayElements) {
            args.add("arrayElements=false")
        }
        if (extension.managedStaticsGiven) {
            args.add("jmcManagedStatics=${if (extension.managedStatics) "on" else "off"}")
        }
        return args
    }
}

/**
 * Extension for configuring the JMC plugin.
 */
open class JmcExtension {
    /** The version of the JMC agent and library to use. */
    var version: String = "0.3.0"

    /** The Maven coordinates of the JMC agent JAR. */
    var agentJar: String = "org.mpi-sws.jmc:jmc-agent"

    /** The Maven coordinates of the JMC library JAR. */
    var libraryJar: String = "org.mpi-sws.jmc:jmc"

    /**
     * Target subproject path for multi-project builds (e.g. ":iceberg-core").
     * When empty (default), the plugin configures the project it is applied to.
     */
    var target: String = ""

    /**
     * Name of the test task to attach the agent to.
     * When set (e.g. "jmcTest"), the plugin creates a dedicated task if it doesn't exist,
     * keeping the regular `test` task unaffected.
     * When empty (default), the agent is attached to all Test tasks.
     */
    var testTask: String = ""

    /** Whether to enable debug mode for the JMC agent (dumps instrumented bytecode). */
    var debug: Boolean = false

    /** The path where debug information will be saved. */
    var debugPath: String = "build/generated/instrumented"

    /** The list of packages to instrument. */
    var instrumentingPackage: List<String> = ArrayList()

    /** The list of packages to exclude from instrumentation. */
    var excludedPackages: List<String> = ArrayList()

    /**
     * The instrumentation level controlling how much bytecode instrumentation is applied.
     * Valid values: "full" (default), "sync_points_only".
     * - "full": instruments every field read/write with yield points (maximum bug-finding power)
     * - "sync_points_only": only instruments synchronization operations (locks, threads, atomics).
     *   Much faster for large codebases where most fields are accessed under locks.
     */
    var instrumentationLevel: String = "full"

    /**
     * Whether to instrument the classes of the Scala library (package `scala`) as well, except a
     * few that JMC leaves out so that the global pool works outside a check and a symbol stays the
     * same object. It is off by default: JMC by default runs static initialisers again at the start
     * of an execution, and then with `true` a correct program can be refused, because initialisers
     * need each other, and the strategy `trust` can hang. A check is also refused if its program and
     * code outside a check, such as a set-up, both call `println`. Without it, JMC does not see what
     * the program does inside the library, for example in a mutable collection or a `Promise`.
     *
     * To see most races in the mutable collections only, name `scala.collection.mutable.` in
     * `instrumentingPackage` next to the packages of the program, which is left out if it is not
     * named. Races on a `Promise` or a `Future` are then still not seen. Use `random` or `pct` then,
     * not `trust`.
     *
     * If the library is off, a program whose own package is in `scala` has to name it in
     * `instrumentingPackage`, for example `scala.concurrent.mytest`; `scala` and `scala.` alone do not
     * turn the library on. If this property is not set, the agent stops with an error at these two and
     * at `scala.*`. If it is set to `false`, they are accepted, and `scala` still covers other packages,
     * such as `scalax` and `scalatest`.
     */
    var scalaLibrary: Boolean = false
        set(value) {
            field = value
            scalaLibraryGiven = true
        }

    /** Whether the build script sets [scalaLibrary]; the agent tells `false` from no setting. */
    internal var scalaLibraryGiven: Boolean = false
        private set

    /**
     * Whether accesses to array elements are events for the strategies that need them, such as trust.
     * Without them such a check says that it is incomplete if the program uses an array.
     */
    var arrayElements: Boolean = true

    /**
     * Whether each execution initialises an instrumented class at its first use, instead of running
     * its static initialiser again at the start of an execution. Only the strategies `random`, `pct`,
     * `fair-pct` and `trust` support it: under another one, a check ends with "not supported" at the
     * first use of a class that has to be initialised in this way. If this property is not set, the
     * agent uses its default, which is off.
     */
    var managedStatics: Boolean = false
        set(value) {
            field = value
            managedStaticsGiven = true
        }

    /**
     * Stops the build if a Groovy build script gives a text, such as `managedStatics = "off"`. Without
     * this method, Groovy would take every text that is not empty as `true`. `null` is refused too, for
     * example from `findProperty` if the project property is not set.
     *
     * @param value the text or `null`
     * @throws GradleException always
     */
    fun setManagedStatics(value: CharSequence?) {
        throw GradleException(
            "The property managedStatics in the jmc block must be true or false, without quotes; found: " +
                (if (value == null) "null" else "\"$value\"") +
                ". A project property is a text: convert it with toBoolean()."
        )
    }

    /** Whether the build script sets [managedStatics]; if not, the agent gets no such option. */
    internal var managedStaticsGiven: Boolean = false
        private set
}
