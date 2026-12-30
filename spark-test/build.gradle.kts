// The tests of a race in Spark's BlockInfoManager. They run twice: with the class that Spark 4.3.0 has published,
// where those in src/spark/resources/expected-failures.txt have to fail, and with a repaired one
// (third-party/spark), where all have to pass:
//
//   ./gradlew --continue :spark-test:testLockRace
//
// Nothing here is in the source sets main and test, so `build`, `check` and `test` neither compile nor download it.

plugins {
    id("java")
}

repositories {
    mavenCentral()
}

// Jars named one by one, without what their POMs ask for.
fun namedJars(name: String): Configuration =
    configurations.create(name) {
        isCanBeConsumed = false
        isTransitive = false
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            // Guava has a variant for Android too.
            attribute(
                TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(TargetJvmEnvironment.STANDARD_JVM)
            )
        }
    }

val sparkLibs = namedJars("sparkLibs")
val scalaCompiler = namedJars("scalaCompiler")

val spark: SourceSet = sourceSets.create("spark") {
    compileClasspath = sparkLibs + compileClasspath
}

// Starts the tests and compares their results with the expected ones.
val runner: SourceSet = sourceSets.create("runner") {
    compileClasspath = configurations["sparkRuntimeClasspath"]
}

dependencies {
    "sparkImplementation"(project(":core"))
    "sparkImplementation"("org.junit.jupiter:junit-jupiter:5.7.1")
    // Also when compiling: it decides the version of JUnit, as in integration-test.
    "sparkImplementation"("org.junit.platform:junit-platform-launcher:1.13.4")

    val sparkVersion = "4.3.0"
    listOf(
        "org.apache.spark:spark-core_2.13:$sparkVersion",
        "org.apache.spark:spark-common-utils_2.13:$sparkVersion",
        "org.apache.spark:spark-common-utils-java_2.13:$sparkVersion",
        "org.apache.spark:spark-config_2.13:$sparkVersion",
        "org.apache.spark:spark-network-common_2.13:$sparkVersion",
        "org.apache.spark:spark-network-shuffle_2.13:$sparkVersion",
        "org.apache.spark:spark-tags_2.13:$sparkVersion",
        "org.apache.spark:spark-unsafe_2.13:$sparkVersion",
        "org.apache.spark:spark-launcher_2.13:$sparkVersion",
        "org.scala-lang:scala-library:2.13.18",
        "com.google.guava:guava:33.8.0-jre",
        "com.fasterxml.jackson.core:jackson-core:2.21.2",
        "com.fasterxml.jackson.core:jackson-databind:2.21.2",
        "com.fasterxml.jackson.core:jackson-annotations:2.22",
        "com.fasterxml.jackson.module:jackson-module-scala_2.13:2.21.2",
        "com.thoughtworks.paranamer:paranamer:2.8.3",
        "org.apache.hadoop:hadoop-common:3.5.0",
        "org.apache.ivy:ivy:2.5.3",
        "org.scala-lang.modules:scala-xml_2.13:2.4.0",
        "org.apache.commons:commons-lang3:3.18.0",
        "commons-io:commons-io:2.18.0",
        "org.apache.logging.log4j:log4j-api:2.25.5",
        "org.apache.logging.log4j:log4j-core:2.25.5",
        "org.slf4j:slf4j-api:2.0.20",
    ).forEach { sparkLibs("$it@jar") }

    listOf(
        "org.scala-lang:scala-compiler:2.13.16",
        "org.scala-lang:scala-reflect:2.13.16",
        "org.scala-lang:scala-library:2.13.18",
    ).forEach { scalaCompiler("$it@jar") }
}

// The compiler is called by its main class: Gradle's plugin for Scala would need more jars.
val repairedClasses = layout.buildDirectory.dir("repaired-classes")
val compileRepaired = tasks.register<JavaExec>("compileRepaired") {
    description = "Compiles the repaired BlockInfoManager."
    val source = layout.projectDirectory.file("third-party/spark/BlockInfoManager.scala")
    inputs.file(source)
    inputs.files(sparkLibs)
    outputs.dir(repairedClasses)
    classpath = scalaCompiler
    mainClass.set("scala.tools.nsc.Main")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "-release", "17", "-nowarn",
            "-d", repairedClasses.get().asFile.path,
            "-cp", sparkLibs.asPath,
            source.asFile.path
        )
    })
    doFirst {
        repairedClasses.get().asFile.deleteRecursively()
        repairedClasses.get().asFile.mkdirs()
    }
}

// `variant` is a mode of the runner. `first` comes before Spark's jars on the class path. The runner checks that
// BlockInfoManager was loaded from the file or directory `origin`.
fun registerVariant(name: String, variant: String, first: FileCollection, origin: () -> File) =
    tasks.register<JavaExec>(name) {
        group = "verification"
        description = "Runs the tests of Spark's lock race with the $variant BlockInfoManager."
        dependsOn(":agent:agentJar", ":core:jar")
        classpath = first + spark.output + runner.output + sparkLibs + configurations["sparkRuntimeClasspath"]
        mainClass.set("org.mpi_sws.jmctests.spark.RunRaceTests")
        val agentJar = project(":agent").projectDir.resolve("build/libs/agent.jar").path
        val jmcRuntimeJar =
            project(":core").projectDir.resolve("build/libs/core-${project(":core").version}.jar").path
        argumentProviders.add(CommandLineArgumentProvider {
            listOf(
                variant,
                origin().path,
                file("src/spark/resources/expected-failures.txt").path,
                layout.buildDirectory.dir("lock-race/$variant").get().asFile.path,
                spark.output.classesDirs.asPath,
                // Spark's locks are made by Guava's Striped. The published jars can have a copy of it in the
                // package org.sparkproject.guava.
                "-javaagent:$agentJar=instrumentingPackages=org.mpi_sws.jmc.test;org.apache.spark.storage;" +
                    "com.google.common.util.concurrent;org.sparkproject.guava.util.concurrent," +
                    "jmcRuntimeJarPath=$jmcRuntimeJar"
            )
        })
    }

val testPublishedLocks = registerVariant("testPublishedLocks", "published", files()) {
    sparkLibs.files.single { it.name.startsWith("spark-core_") }
}
val testRepairedLocks = registerVariant("testRepairedLocks", "repaired", files(compileRepaired)) {
    repairedClasses.get().asFile
}

tasks.register("testLockRace") {
    group = "verification"
    description = "Runs the tests of Spark's lock race with the published and with the repaired BlockInfoManager."
    dependsOn(testPublishedLocks, testRepairedLocks)
}
