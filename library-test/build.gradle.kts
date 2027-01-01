// Small programs on classes of published libraries, and some on classes of the JDK, each with its known result: JMC
// finds an error, or it ends the search after a fixed number of executions.
//
//   ./gradlew :library-test:testLibraries
//
// Nothing here is in the source sets main and test, so `build`, `check` and `test` neither compile nor download it.

import java.time.Duration

plugins {
    id("java")
}

repositories {
    mavenCentral()
}

// The published jars, without what their POMs ask for: the programs do not need it.
val libraries = configurations.create("libraries") {
    isCanBeConsumed = false
    isTransitive = false
}

val programs: SourceSet = sourceSets.create("programs") {
    compileClasspath = libraries
}

val libraryTests: SourceSet = sourceSets.create("libraryTests") {
    compileClasspath = programs.output + libraries + compileClasspath
    runtimeClasspath = output + programs.output + libraries + runtimeClasspath
}

dependencies {
    libraries("ch.qos.logback:logback-core:1.6.10")
    libraries("dev.failsafe:failsafe:3.3.2")
    libraries("io.dropwizard.metrics:metrics-core:4.2.40")
    libraries("org.apache.commons:commons-pool2:2.13.1")
    // An old version on purpose: the two errors are in it. Only this module uses it, and nothing of it is published.
    libraries("log4j:log4j:1.2.15")

    "libraryTestsImplementation"(project(":core"))
    "libraryTestsImplementation"("org.junit.jupiter:junit-jupiter:5.7.1")
    "libraryTestsImplementation"("org.junit.platform:junit-platform-launcher:1.13.4")
}

// How many tests testLibraries has to run. A test that is skipped or not found must not go unnoticed. Not
// checked if --tests chooses some of them.
val expectedTests = 59L
val allTests = gradle.startParameter.taskRequests.none { request -> request.args.any { it.startsWith("--tests") } }

tasks.register<Test>("testLibraries") {
    group = "verification"
    description = "Checks the programs on published libraries."
    dependsOn(":agent:agentJar", ":core:jar")
    testClassesDirs = libraryTests.output.classesDirs
    classpath = libraryTests.runtimeClasspath
    useJUnitPlatform()
    // A JVM for each test class: no class has been initialised by the test of another library.
    setForkEvery(1)
    timeout.set(Duration.ofMinutes(20))
    val agentJar = project(":agent").projectDir.resolve("build/libs/agent.jar").path
    val jmcRuntimeJar = project(":core").projectDir.resolve("build/libs/core-${project(":core").version}.jar").path
    // jmcManagedStatics: a class is initialised at its first use in each execution.
    jvmArgs(
        "-javaagent:$agentJar=instrumentingPackages=ch.qos.logback.core.util;dev.failsafe;" +
            "org.mpi_sws.jmctests.libraries.failsafe;com.codahale.metrics;org.apache.commons.pool2;" +
            "org.apache.log4j;org.mpi_sws.jmctests.small,jmcManagedStatics=on,jmcRuntimeJarPath=$jmcRuntimeJar"
    )
    outputs.upToDateWhen { false }
    afterSuite(KotlinClosure2<TestDescriptor, TestResult, Unit>({ suite, result ->
        if (allTests && suite.parent == null && result.failedTestCount == 0L &&
            (result.successfulTestCount != expectedTests || result.skippedTestCount != 0L)
        ) {
            throw GradleException(
                "testLibraries: ${result.successfulTestCount} tests passed and ${result.skippedTestCount} were " +
                    "skipped, but all $expectedTests have to run"
            )
        }
    }))
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
