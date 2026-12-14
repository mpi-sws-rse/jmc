plugins {
    id("java")
    id("application")
}

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter-api:5.13.4")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass.set("org.mpi_sws.jmc.jmtref.Main")
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("theoremCheck") {
    description = "Tests the stage-state statements on random programs: -Pargs=\"<programs> <first seed> [max accesses] [max states]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.TheoremCheck")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("parentCheck") {
    description = "Experiment on parent functions for stage states: -Pargs=\"<programs> <first seed> [max accesses] [max states]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.ParentCheck")
    systemProperty("jmtref.strict", (project.findProperty("strict") as String?) ?: "false")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("cycleCheck") {
    description = "Compares validity with acyclicity of program order and reads-from: -Pargs=\"<programs> <first seed> [max accesses] [max states] [volatile]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.CycleCheck")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("commitGraphCheck") {
    description = "Experiment on committed graphs: -Pargs=\"<programs> <first seed> [max accesses] [max states]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.CommitGraphCheck")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("readTreeCheck") {
    description = "Experiment on a tree of valid executions: -Pargs=\"<programs> <first seed> [max accesses] [max states]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.ReadTreeCheck")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("readTreeExplorer") {
    description = "Stateless explorer of valid executions against the reference search: -Pargs=\"<programs> <first seed> [max accesses] [max states]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.ReadTreeExplorer")
    systemProperty("jmtref.noObligations", (project.findProperty("noObligations") as String?) ?: "false")
    systemProperty("jmtref.batch", (project.findProperty("batch") as String?) ?: "1")
    systemProperty("jmtref.cheapParent", (project.findProperty("cheapParent") as String?) ?: "false")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("lazyCheck") {
    description = "Lazy stage paths against the reference search: -Pargs=\"<programs> <first seed> [max accesses] [max states] [volatile]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.LazyCheck")
    systemProperty("jmtref.batch", (project.findProperty("batch") as String?) ?: "2")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("pinnedRuns") {
    description = "Generator of the executions that realize a set of pinned reads, against the reference enumeration: -Pargs=\"<programs> <first seed> [max accesses] [volatile]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.PinnedRuns")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}

tasks.register<JavaExec>("lazyExplorer") {
    description = "Explorer of lazy states with generated executions, against the reference search: -Pargs=\"<programs> <first seed> [max accesses] [max states] [volatile|updates|threads]\""
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.mpi_sws.jmc.jmtref.LazyExplorer")
    systemProperty("jmtref.cacheRuns", (project.findProperty("cacheRuns") as String?) ?: "false")
    systemProperty("jmtref.extend", (project.findProperty("extend") as String?) ?: "false")
    systemProperty("jmtref.sameOrder", (project.findProperty("sameOrder") as String?) ?: "false")
    systemProperty("jmtref.batch", (project.findProperty("batch") as String?) ?: "2")
    args = (project.findProperty("args") as String? ?: "100 1").split(" ")
    maxHeapSize = "8g"
}
