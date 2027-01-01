plugins {
    id("java")
    kotlin("jvm")
    id("com.gradle.plugin-publish") version "1.3.1"
    signing
}

signing {
    // Only sign when publishing to remote repositories, not mavenLocal
    isRequired = false
}

group = "org.mpi_sws.jmc.gradle"
version = "0.3.0"

repositories {
    mavenCentral()
    mavenLocal()
}

java {
    withSourcesJar()
    withJavadocJar()
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter-api:5.13.4")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
}

tasks.test {
    useJUnitPlatform()
}

gradlePlugin {
    website.set("https://jmc.mpi-sws.org")
    vcsUrl.set("https://github.com/mpi-sws-rse/jmc.git")
    plugins {
        create("jmc") {
            id = "org.mpi_sws.jmc.gradle"
            implementationClass = "org.mpi_sws.jmc.gradle.JmcPlugin"
            displayName = "JMC Plugin"
            description = "A plugin for the JMC model checker - jmc.mpi-sws.org"
            tags.set(listOf("jmc", "model-checker", "java"))
        }
    }
}

publishing {
    repositories {
        mavenLocal()
    }
}
