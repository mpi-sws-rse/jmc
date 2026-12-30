package org.mpi_sws.jmctests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.EngineDiscoveryRequest;
import org.junit.platform.engine.EngineExecutionListener;
import org.junit.platform.engine.ExecutionRequest;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestEngine;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * What {@link RecordTests} writes for the tests that started and for those that did not.
 *
 * <p>An engine that has the id of the engine of JMC plans tests and does not start all of them. It runs
 * in a JVM of its own, because {@link RecordTests} reads the name of its file from the environment.
 * JUnit finds the listener there as in the build.
 */
class RecordTestsTest {

    @TempDir Path dir;

    @Test
    void plannedTestThatNeitherStartedNorWasSkipped_isRecordedAsNotStarted() throws Exception {
        Path record = dir.resolve("record");
        Path output = dir.resolve("output");
        ProcessBuilder builder =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                RunEngine.class.getName())
                        .redirectErrorStream(true)
                        .redirectOutput(output.toFile());
        builder.environment().put("JMC_TESTS_RUN", record.toString());
        Process process = builder.start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the program does not end");
        } finally {
            process.destroyForcibly().waitFor();
        }
        assertEquals(0, process.exitValue(), Files.readString(output));
        assertTrue(Files.exists(record), "no record; output: " + Files.readString(output));
        assertEquals(
                List.of(
                        "samples.Run#failed",
                        "samples.Run#forgotten (did not start)",
                        "samples.Run#passed"),
                Files.readAllLines(record).stream().sorted().toList());
    }

    /** Runs the engine of this test alone, with the listeners of the class path. */
    static final class RunEngine {

        public static void main(String[] none) {
            LauncherConfig config =
                    LauncherConfig.builder()
                            .enableTestEngineAutoRegistration(false)
                            .addTestEngines(new ForgetfulEngine())
                            .build();
            LauncherFactory.create(config)
                    .execute(LauncherDiscoveryRequestBuilder.request().build());
        }
    }

    /** Reports a result or a skip for each test and container but one. */
    private static final class ForgetfulEngine implements TestEngine {

        @Override
        public String getId() {
            return "jmc-test-engine";
        }

        @Override
        public TestDescriptor discover(EngineDiscoveryRequest request, UniqueId id) {
            EngineDescriptor engine = new EngineDescriptor(id, "forgetful");
            addClass(engine, "samples.Run", "passed", "failed", "skipped", "forgotten");
            addClass(engine, "samples.Skipped", "below");
            return engine;
        }

        private static void addClass(TestDescriptor engine, String name, String... methods) {
            TestDescriptor ofClass =
                    new Node(engine, "class", name, ClassSource.from(name), Node.Type.CONTAINER);
            for (String method : methods) {
                new Node(
                        ofClass, "method", method, MethodSource.from(name, method), Node.Type.TEST);
            }
        }

        @Override
        public void execute(ExecutionRequest request) {
            execute(request.getRootTestDescriptor(), request.getEngineExecutionListener());
        }

        private static void execute(TestDescriptor test, EngineExecutionListener listener) {
            switch (test.getDisplayName()) {
                case "forgotten" -> {}
                case "skipped", "samples.Skipped" -> listener.executionSkipped(test, "skipped");
                default -> {
                    listener.executionStarted(test);
                    test.getChildren().forEach(child -> execute(child, listener));
                    listener.executionFinished(
                            test,
                            test.getDisplayName().equals("failed")
                                    ? TestExecutionResult.failed(new AssertionError("failed"))
                                    : TestExecutionResult.successful());
                }
            }
        }
    }

    /** A class or a method, which adds itself to its parent. */
    private static final class Node extends AbstractTestDescriptor {

        private final Type type;

        Node(TestDescriptor parent, String kind, String name, TestSource source, Type type) {
            super(parent.getUniqueId().append(kind, name), name, source);
            this.type = type;
            parent.addChild(this);
        }

        @Override
        public Type getType() {
            return type;
        }
    }
}
