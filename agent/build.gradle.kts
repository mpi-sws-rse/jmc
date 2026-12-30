import java.util.Base64

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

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
    id("maven-publish")
    id("com.gradleup.shadow") version "9.0.0-beta9"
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

tasks.withType<Javadoc> {
    (options as StandardJavadocDocletOptions).apply {
        addStringOption("doctitle", "JMC Model Checker Agent API")
    }
}

dependencies {
    implementation("org.ow2.asm:asm:9.8")
    implementation("org.ow2.asm:asm-util:9.8")
    implementation("org.ow2.asm:asm-tree:9.8")
    implementation(project(":core"))
    implementation("org.apache.logging.log4j:log4j-api:2.25.5")
    implementation("org.apache.logging.log4j:log4j-api-kotlin:1.5.0")
    implementation("org.apache.logging.log4j:log4j-core:2.25.5")
    implementation("org.junit.platform:junit-platform-engine:1.11.3")
    testImplementation("org.junit.platform:junit-platform-launcher:1.13.4")
    testImplementation("org.junit.jupiter:junit-jupiter:5.7.1")
}

tasks.register("agentJar", ShadowJar::class) {
    archiveVersion.set("")
    archiveClassifier.set("")
    mergeServiceFiles()
    configurations.add(project.configurations.getByName("runtimeClasspath"))
    from(sourceSets["main"].output)

    manifest {
        attributes["Premain-Class"] = "org.mpi_sws.jmc.agent.InstrumentationAgent"
        attributes["Can-Redefine-Classes"] = "true"
        attributes["Can-Retransform-Classes"] = "true"
    }
}

tasks.withType<Javadoc> {
    (options as StandardJavadocDocletOptions).apply {
        addStringOption("doctitle", "JMC Model Checker Agent API")
    }
}

tasks.register<Jar>("agentJavadocJar") {
    archiveClassifier.set("javadoc")
    from(tasks.named("javadoc"))
}

tasks.register<Jar>("agentSourcesJar") {
    archiveClassifier.set("sources")
    from(sourceSets["main"].allSource)
}

tasks.assemble {
    dependsOn("agentJar")
}

tasks.test {
    useJUnitPlatform()

    dependsOn("agentJar")
    // One test compares the agent's output over the compiled test classes of these modules.
    dependsOn(":integration-test:testClasses", ":core:testClasses")
    // One test compares with a reference agent if one is given: a run with it is another run.
    val referenceAgent = providers.environmentVariable("JMC_STATICINIT_REF_AGENT_JAR")
    inputs.property("referenceAgent", referenceAgent.orElse(""))
    if (referenceAgent.isPresent) {
        inputs.file(referenceAgent.get()).withPropertyName("referenceAgentJar").optional()
    }
}

// Create a publication for the agent jar
publishing {
    publications {
        create<MavenPublication>("maven") {
            pom {
                name = "JMC Agent"
                description = "A Java agent for instrumenting Java programs"
                url = "https://github.com/mpi-sws-rse/jmc"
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
            artifactId = "jmc-agent"
            artifact(tasks["agentSourcesJar"])
            artifact(tasks["agentJavadocJar"])
            artifact(tasks["agentJar"])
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
