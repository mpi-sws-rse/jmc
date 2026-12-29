buildscript {
    // Pin patched versions of vulnerable dependencies pulled transitively onto the
    // Shadow plugin classpath by com.gradleup.shadow:9.0.0-beta9:
    //  - plexus-utils 4.0.2: Directory Traversal in Expand.extractFile (< 4.0.3)
    //  - log4j-core 2.24.3: log injection / TLS hostname verification issues (< 2.25.4)
    //  - log4j-api/log4j-core: improper encoding of non-finite floating-point values
    //    during MapMessage JSON serialization, producing invalid JSON
    //    (>= 2.13.1, < 2.25.5). log4j-api and log4j-core ship as a matched pair —
    //    keep both on the same version.
    // Remove each once a Shadow release bundles the patched version.
    configurations.classpath {
        resolutionStrategy {
            force("org.codehaus.plexus:plexus-utils:4.0.3")
            force("org.apache.logging.log4j:log4j-core:2.25.5")
            force("org.apache.logging.log4j:log4j-api:2.25.5")
        }
    }
}

plugins {
    id("java")
    id("checkstyle")
    id("com.gradleup.shadow") version "9.0.0-beta9"
    id("maven-publish")
}

repositories {
    mavenCentral()
    mavenLocal()
}

checkstyle {
    toolVersion = "12.3.1"
}


dependencies {
    implementation("org.apache.logging.log4j:log4j-api:2.25.5")
    implementation("org.apache.logging.log4j:log4j-core:2.25.5")
    implementation("org.junit.platform:junit-platform-engine:1.11.3")
    testImplementation("org.junit.platform:junit-platform-launcher:1.13.4")
    implementation(project(":core"))
    implementation("com.google.guava:guava:33.7.2-jre")
    testImplementation("org.junit.jupiter:junit-jupiter:5.7.1")
    implementation("org.junit.jupiter:junit-jupiter:5.7.1")
}

// Attaches the JMC agent to a test task. `extraAgentArgs` is inserted into the agent's argument
// list as it is (empty, or options each followed by a comma).
fun Test.useJmcAgent(extraAgentArgs: String) {
    useJUnitPlatform()
    dependsOn(":agent:agentJar")

    val agentJar = project(":agent").projectDir.resolve("build/libs").resolve("agent.jar").absolutePath
    val jmcRuntimeJar = project(":core").projectDir.resolve("build/libs/core-${project(":core").version}.jar").absolutePath

    val agentArg =
        "-javaagent:$agentJar=debug,instrumentingPackages=org.mpi_sws.jmc.test," +
            "${extraAgentArgs}jmcRuntimeJarPath=$jmcRuntimeJar"
    jvmArgs(agentArg)

    // These tests need the agent option readValues; they run in testReadValues.
    exclude("**/jmt/**")
    exclude("**/mpmem/**")
}

// Test task with the agent option readValues: an instrumented field read takes its value from
// the scheduling strategy. Runs the tests of the strategy jmt, which supplies these values, and the
// shared-memory tests of the strategy must.
tasks.register<Test>("testReadValues") {
    useJUnitPlatform()
    dependsOn(":agent:agentJar")

    val agentJar = project(":agent").projectDir.resolve("build/libs").resolve("agent.jar").absolutePath
    val jmcRuntimeJar = project(":core").projectDir.resolve("build/libs/core-${project(":core").version}.jar").absolutePath

    val agentArg =
        "-javaagent:$agentJar=debug,instrumentingPackages=org.mpi_sws.jmc.test,readValues=true,jmcRuntimeJarPath=$jmcRuntimeJar"
    jvmArgs(agentArg)

    include("**/jmt/**")
    include("**/mpmem/**")

    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.test {
    useJmcAgent("")
}

// The same tests as `test`, in a JVM whose agent manages static initialization
// (jmcManagedStatics=on): a class is initialized at its first use in each execution. The mode is
// fixed per JVM, so it needs a task of its own. The task is not part of `check` or `build`; it runs
// only when it is requested by name.
tasks.register<Test>("testManagedStatics") {
    description = "Runs the integration tests with the agent option jmcManagedStatics=on."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJmcAgent("jmcManagedStatics=on,")
}

// Test task with SYNC_POINTS_ONLY instrumentation level (no field read/write yields).
// Use this to verify that ConcurrentHashMap and CompletableFuture scenarios work
// when field-level instrumentation is disabled.
tasks.register<Test>("testSyncPointsOnly") {
    useJUnitPlatform()
    dependsOn(":agent:agentJar")

    val agentJar = project(":agent").projectDir.resolve("build/libs").resolve("agent.jar").absolutePath
    val jmcRuntimeJar = project(":core").projectDir.resolve("build/libs/core-${project(":core").version}.jar").absolutePath

    val agentArg =
        "-javaagent:$agentJar=debug,instrumentingPackages=org.mpi_sws.jmc.test,instrumentationLevel=sync_points_only,jmcRuntimeJarPath=$jmcRuntimeJar"
    jvmArgs(agentArg)

    // Only run the caffeine reproduction tests
    include("**/caffeine/**")

    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// The list of the tests as JUnit finds them, and the record of the tests that ran: see test-tools.
sourceSets.test {
    java.srcDir(rootDir.resolve("test-tools/java"))
    resources.srcDir(rootDir.resolve("test-tools/resources"))
}

tasks.register<JavaExec>("listTests") {
    description = "Writes the test methods that JUnit finds to build/test-list.tsv, with their state."
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "org.mpi_sws.jmctests.ListTests"
    args(layout.buildDirectory.file("test-list.tsv").get().asFile.path)
    args(sourceSets.test.get().output.classesDirs.files.map { it.path })
    outputs.upToDateWhen { false }
}

// scripts/integration-tests.sh sets this variable. It keeps the output of each run in a file, which then has what a
// test had printed also if the test is killed.
tasks.withType<Test>().configureEach {
    if (System.getenv("JMC_TESTS_RUN") != null) {
        testLogging.showStandardStreams = true
    }
}
