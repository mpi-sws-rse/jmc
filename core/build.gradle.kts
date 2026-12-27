import java.util.Base64

plugins {
    id("java")
    id("checkstyle")
    id("maven-publish")
    id("java-library")
    signing
}

repositories {
    mavenCentral()
    mavenLocal()
}

checkstyle {
    toolVersion = "12.3.1"
}

java {
    withSourcesJar()
    withJavadocJar()
}

dependencies {
    implementation("org.sosy-lab:java-smt:6.0.0")
    implementation("org.sosy-lab:javasmt-solver-z3:4.16.0")
    implementation("com.google.code.gson:gson:2.10.1")
    // java-smt 6.0.0 brings Guava 33.4.8-jre: unbounded allocation when deserializing
    // CompactHashMap/CompactHashSet/MapMakerInternalMap (<= 33.7.1). Declared directly so the
    // patched version is also a runtime dependency in the published POM, which Maven consumers
    // resolve ahead of java-smt's. Remove once java-smt brings a patched version.
    // Before kotlin-compiler, whose jar contains an old Guava: the first one on the class path counts.
    implementation("com.google.guava:guava:33.7.2-jre")
    implementation("org.jetbrains.kotlin", "kotlin-compiler", "1.9.22") // 1.9.22
    implementation("commons-cli:commons-cli:1.6.0")
    implementation("org.apache.logging.log4j:log4j-api:2.25.5")
    implementation("org.apache.logging.log4j:log4j-api-kotlin:1.5.0")
    implementation("org.apache.logging.log4j:log4j-core:2.25.5")
    implementation("org.junit.platform:junit-platform-engine:1.11.3")
    testImplementation("org.junit.platform:junit-platform-launcher:1.13.4")
    testImplementation("org.jetbrains.kotlin:kotlin-test:1.9.22")
    testImplementation("org.junit.jupiter:junit-jupiter-api:5.10.0")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.10.0")
}

// The build's identity for witness graph files: the JMC commit, from JMC_COMMIT if set (node trees
// copied without .git), else git (with -dirty for modified tracked files), else "unknown".
fun jmcCommit(): String {
    System.getenv("JMC_COMMIT")?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    fun git(vararg a: String): String? = try {
        val p = ProcessBuilder(listOf("git") + a).directory(rootDir).redirectErrorStream(false).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (p.waitFor() == 0) out else null
    } catch (e: Exception) {
        null
    }
    // Only JMC's own repository (or worktree) counts: a tree copied into another checkout has no commit.
    val top = git("rev-parse", "--show-toplevel") ?: return "unknown"
    if (File(top).canonicalFile != rootDir.canonicalFile) {
        return "unknown"
    }
    val head = git("rev-parse", "HEAD") ?: return "unknown"
    val dirty = git("status", "--porcelain", "--untracked-files=no") ?: return "unknown"
    return if (dirty.isEmpty()) head else "$head-dirty"
}

val jmcBuildInfo by tasks.registering {
    val out = layout.buildDirectory.dir("generated/jmc-build")
    // JMC_COMMIT is an input: a rebuild with another value never keeps the old commit (the task also reruns every
    // build, since git's HEAD and the work tree's state are not inputs Gradle can see).
    inputs.property("jmcCommit", providers.environmentVariable("JMC_COMMIT").orElse(""))
    outputs.dir(out)
    outputs.upToDateWhen { false }
    doLast {
        val f = out.get().file("org/mpi_sws/jmc/jmc-build.properties").asFile
        f.parentFile.mkdirs()
        f.writeText("commit=" + jmcCommit() + "\n")
    }
}

sourceSets.main {
    resources.srcDir(jmcBuildInfo)
}

tasks.withType<Javadoc> {
    (options as StandardJavadocDocletOptions).apply {
        addStringOption("doctitle", "JMC Model Checker API")
    }
}

tasks.test {
    useJUnitPlatform()
}

// The Must API's tests with process bodies on virtual threads (-Djmc.mp.virtualThreads=true) and one carrier
// thread. Needs a JDK 21 or later, given as -Pjdk21=<its home>; not part of `check`.
tasks.register<Test>("testVirtualThreads") {
    description = "Runs the api.mp tests with process bodies on virtual threads (needs -Pjdk21=<JDK 21 home>)."
    group = "verification"
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("org.mpi_sws.jmc.api.mp.*")
    val jdk21 = providers.gradleProperty("jdk21")
    onlyIf("needs -Pjdk21") { jdk21.isPresent }
    if (jdk21.isPresent) {
        executable = "${jdk21.get()}/bin/java"
    }
    systemProperty("jmc.mp.virtualThreads", "true")
    systemProperty("jdk.virtualThreadScheduler.parallelism", "1")
    systemProperty("jdk.virtualThreadScheduler.maxPoolSize", "1")
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            pom {
                name = "JMC Model Checker"
                description = "A generic model checker for Java programs"
                url = "https://jmc.mpi-sws.org"
                licenses {
                    license {
                        name.set("Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("mpi-sws-rse")
                        name.set("MPI-SWS RSE Team")
                        email.set("rupak@mpi-sws.org")
                    }
                }
                scm {
                    connection.set("scm:git:https://github.com/mpi-sws-rse/jmc.git")
                    developerConnection.set("scm:git:ssh://github.com/mpi-sws-rse/jmc.git")
                    url.set("https://github.com/mpi-sws-rse/jmc")
                }
            }
            artifactId = "jmc"
            from(components["java"])
        }
    }

    repositories {
        mavenLocal()
        // The release bundle: scripts/publish.sh zips this directory and uploads it to the Central Portal.
        maven {
            name = "staging"
            setUrl(rootProject.layout.buildDirectory.dir("staging-deploy"))
        }
    }
}

// Signing for Maven Central: the CI provides the armored private key base64-encoded in one line (SIGNING_KEY) and
// its passphrase (SIGNING_PASSWORD). Without SIGNING_KEY nothing is signed (a local or dry run).
signing {
    val encodedKey = System.getenv("SIGNING_KEY")
    if (!encodedKey.isNullOrBlank()) {
        val key = String(Base64.getDecoder().decode(encodedKey.trim()), Charsets.UTF_8)
        useInMemoryPgpKeys(key, System.getenv("SIGNING_PASSWORD") ?: "")
        sign(publishing.publications["maven"])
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
