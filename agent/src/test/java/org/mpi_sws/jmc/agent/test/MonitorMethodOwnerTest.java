package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Calls of {@code wait} and {@code notify} that name a class of the program as the owner. The Java
 * compiler writes {@code java/lang/Object} there, the Scala compiler the type of the receiver. The
 * methods are final in Object, so both are the same call. Nothing is loaded or run.
 */
class MonitorMethodOwnerTest {

    private static final String OBJECT = "java/lang/Object";

    private static final String MONITOR = "com/example/Monitor";

    /** An interface; a call that names it is another instruction. */
    private static final String SIGNAL = "com/example/Signal";

    private static final String BELL = "com/example/Bell";

    private static final String JMC_OBJECT = "org/mpi_sws/jmc/api/JmcObject.";

    /** A method for each call; each method calls it on {@code this}. */
    private static byte[] monitor(String owner) {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, MONITOR, null, OBJECT, null);
        call(w, "callWait", owner, "wait", "()V");
        call(w, "callTimedWait", owner, "wait", "(J)V");
        call(w, "callWaitWithNanos", owner, "wait", "(JI)V");
        call(w, "callNotify", owner, "notify", "()V");
        call(w, "callNotifyAll", owner, "notifyAll", "()V");
        w.visitEnd();
        return w.toByteArray();
    }

    /** The class declares methods with the names of those of Object and with other parameters. */
    private static byte[] bell() {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, BELL, null, OBJECT, null);
        String event = "(Lcom/example/Event;)V";
        for (String name : new String[] {"wait", "notify", "notifyAll"}) {
            MethodVisitor own = w.visitMethod(Opcodes.ACC_PUBLIC, name, event, null, null);
            own.visitCode();
            own.visitInsn(Opcodes.RETURN);
            own.visitMaxs(0, 0);
            own.visitEnd();
            call(w, "callOwn_" + name, BELL, name, event);
        }
        call(w, "callNotify", BELL, "notify", "()V");
        w.visitEnd();
        return w.toByteArray();
    }

    private static void call(
            ClassWriter w, String method, String owner, String name, String descriptor) {
        boolean isInterface = owner.equals(SIGNAL);
        MethodVisitor mv = w.visitMethod(Opcodes.ACC_PUBLIC, method, "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        if (descriptor.startsWith("(J")) {
            mv.visitInsn(Opcodes.LCONST_1);
        }
        if (descriptor.equals("(JI)V")) {
            mv.visitInsn(Opcodes.ICONST_1);
        }
        if (descriptor.startsWith("(L")) {
            mv.visitInsn(Opcodes.ACONST_NULL);
        }
        mv.visitMethodInsn(
                isInterface ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL,
                owner,
                name,
                descriptor,
                isInterface);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    /** The calls and the constants in each method of the output that starts with {@code call}. */
    private static Map<String, List<String>> transformed(String options, String name, byte[] file)
            throws Exception {
        byte[] output =
                new PremainInstrumentor(new AgentArgs(options))
                        .transform(
                                MonitorMethodOwnerTest.class.getClassLoader(), name, null, null, file);
        ClassNode node = new ClassNode();
        new ClassReader(output).accept(node, 0);
        Map<String, List<String>> methods = new LinkedHashMap<>();
        for (MethodNode method : node.methods) {
            if (method.name.startsWith("call")) {
                List<String> code = new ArrayList<>();
                for (AbstractInsnNode i : method.instructions) {
                    if (i instanceof MethodInsnNode call) {
                        code.add(call.getOpcode() + " " + call.owner + "." + call.name + call.desc);
                    } else if (i instanceof LdcInsnNode constant) {
                        code.add("constant " + constant.cst);
                    }
                }
                methods.put(method.name, code);
            }
        }
        return methods;
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example,readValues=true",
                "instrumentingPackages=com.example,instrumentationLevel=sync_points_only"
            })
    void theOwnerDoesNotMatter(String options) throws Exception {
        sameAsWithObject(options, MONITOR);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example,readValues=true",
                "instrumentingPackages=com.example,instrumentationLevel=sync_points_only"
            })
    void anInterfaceAsOwner(String options) throws Exception {
        sameAsWithObject(options, SIGNAL);
    }

    private static void sameAsWithObject(String options, String owner) throws Exception {
        Map<String, List<String>> object = transformed(options, MONITOR, monitor(OBJECT));
        Map<String, List<String>> own = transformed(options, MONITOR, monitor(owner));

        String replaced = Opcodes.INVOKESTATIC + " " + JMC_OBJECT;
        Map<String, String> expected =
                Map.of(
                        "callWait", "objectWait(Ljava/lang/Object;)V",
                        "callTimedWait", "objectWait(Ljava/lang/Object;J)V",
                        "callNotify", "objectNotify(Ljava/lang/Object;)V",
                        "callNotifyAll", "objectNotifyAll(Ljava/lang/Object;)V");
        expected.forEach(
                (method, call) -> {
                    assertTrue(object.get(method).contains(replaced + call), method + ": " + object);
                    assertEquals(object.get(method), own.get(method), method);
                });

        // Refused by name. The call itself stays, with the owner that it has.
        for (Map<String, List<String>> methods : List.of(object, own)) {
            List<String> code = methods.get("callWaitWithNanos");
            assertTrue(code.contains("constant java.lang.Object.wait(long, int)"), code.toString());
            assertTrue(
                    code.stream().anyMatch(line -> line.contains("JmcRefusal.refuse(")),
                    code.toString());
        }
    }

    /** Only the call without a parameter is the one of Object. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example,instrumentationLevel=sync_points_only"
            })
    void methodsOfTheProgramWithTheseNames(String options) throws Exception {
        Map<String, List<String>> bell = transformed(options, BELL, bell());
        for (String name : new String[] {"wait", "notify", "notifyAll"}) {
            assertEquals(
                    List.of(
                            Opcodes.INVOKEVIRTUAL + " " + BELL + "." + name
                                    + "(Lcom/example/Event;)V"),
                    bell.get("callOwn_" + name),
                    name);
        }
        assertTrue(
                bell.get("callNotify")
                        .contains(
                                Opcodes.INVOKESTATIC + " " + JMC_OBJECT
                                        + "objectNotify(Ljava/lang/Object;)V"),
                bell.toString());
    }
}
