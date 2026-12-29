package org.mpi_sws.jmc.mp.obligation;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What the methods of a class refer to, read from its class file: the one that the compiler wrote, also if an agent has
 * changed the class when it was loaded. The file must have the name of the class and no method that the class has not.
 */
final class ClassCode {

    /** How a method refers to another member. */
    enum Use { VIRTUAL, SPECIAL, STATIC, FIELD, STATIC_FIELD, NEW, CONCAT, CATCH, ASSERT, SAME, HIDE, CLASS, TYPE }

    /**
     * A reference. The owner is an internal name; for {@link Use#CONCAT} the type of an object that is made a part of a
     * text, for {@link Use#CATCH} the type of an exception that is caught, for {@link Use#ASSERT} the class whose
     * assertion status the compiler's flag for {@code assert} has, for {@link Use#SAME} the type of one of two objects
     * that are compared by {@code ==} or {@code !=}, as far as the code shows it, for {@link Use#HIDE}, a {@code
     * finally} that can end without the exception that it interrupted, no type, for {@link Use#CLASS} the class of a
     * class constant, and for {@link Use#TYPE} one in the type of a method handle, method type or dynamic call. These
     * and {@link Use#NEW} have no name and descriptor.
     */
    record Ref(Use use, String owner, String name, String descriptor) {}

    /**
     * A method.
     *
     * @param refs what its instructions refer to, with the methods given to {@code invokedynamic}
     * @param lambdas the methods given to {@code invokedynamic}, by the interface of the object that it makes
     */
    record Method(boolean isStatic, boolean isNative, boolean isAbstract, List<Ref> refs,
                  Map<String, List<Ref>> lambdas) {}

    private static final int MAGIC = 0xCAFEBABE;
    private static final int NATIVE = 0x0100;
    private static final int ABSTRACT = 0x0400;
    private static final String THROWABLE = "java/lang/Throwable";
    private static final String OBJECT = "java/lang/Object";
    private static final Ref STATUS = new Ref(Use.VIRTUAL, "java/lang/Class", "desiredAssertionStatus", "()Z");
    private static final int STATIC = 0x0008;

    /** The methods by name and descriptor. */
    private final Map<String, Method> methods = new HashMap<>();

    private Object[] pool;
    private int[] tags;
    /** The arguments of each bootstrap method, after the method itself. */
    private List<int[]> bootstraps = List.of();

    private ClassCode() {}

    /**
     * Reads the class file of a class through its own loader.
     *
     * @param c the class
     * @return its code
     * @throws IOException if there is no such file, or it cannot be read
     */
    static ClassCode of(Class<?> c) throws IOException {
        String file = c.getName().substring(c.getName().lastIndexOf('.') + 1) + ".class";
        try (InputStream in = c.getResourceAsStream(file)) {
            if (in == null) {
                throw new IOException("no class file");
            }
            ClassCode code = new ClassCode();
            code.read(c, in.readAllBytes());
            return code;
        } catch (RuntimeException e) {
            throw new IOException("the class file is malformed: " + e, e);
        }
    }

    Method method(String nameAndDescriptor) {
        return methods.get(nameAndDescriptor);
    }

    Map<String, Method> methods() {
        return methods;
    }

    private void read(Class<?> c, byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt() != MAGIC) {
            throw new IOException("no class file");
        }
        in.readInt();
        readPool(in);
        in.skipBytes(2);
        String self = name(in.readUnsignedShort()).replace('/', '.');
        in.skipBytes(2);
        in.skipBytes(2 * in.readUnsignedShort());
        for (int n = in.readUnsignedShort(); n > 0; n--) {
            in.skipBytes(6);
            attributes(in, (name, data) -> { });
        }
        Map<String, byte[]> code = new HashMap<>();
        Map<String, List<int[]>> handlers = new HashMap<>();
        Map<String, Integer> access = new HashMap<>();
        for (int n = in.readUnsignedShort(); n > 0; n--) {
            int flags = in.readUnsignedShort();
            String key = (String) pool[in.readUnsignedShort()] + pool[in.readUnsignedShort()];
            access.put(key, flags);
            attributes(in, (name, data) -> {
                if (name.equals("Code")) {
                    data.skipBytes(4);
                    code.put(key, data.readNBytes(data.readInt()));
                    List<int[]> table = new ArrayList<>();
                    for (int left = data.readUnsignedShort(); left > 0; left--) {
                        table.add(new int[] {data.readUnsignedShort(), data.readUnsignedShort(),
                                data.readUnsignedShort(), data.readUnsignedShort()});
                    }
                    handlers.put(key, table);
                }
            });
        }
        attributes(in, (name, data) -> {
            if (name.equals("BootstrapMethods")) {
                bootstraps = new ArrayList<>();
                for (int n = data.readUnsignedShort(); n > 0; n--) {
                    int method = data.readUnsignedShort();
                    int[] all = new int[data.readUnsignedShort() + 1];
                    all[0] = method;
                    for (int i = 1; i < all.length; i++) {
                        all[i] = data.readUnsignedShort();
                    }
                    bootstraps.add(all);
                }
            }
        });
        access.forEach((key, flags) -> {
            List<Ref> refs = new ArrayList<>();
            Map<String, List<Ref>> lambdas = new HashMap<>();
            if (code.containsKey(key)) {
                Set<Integer> closing = caught(code.get(key), handlers.get(key), refs);
                instructions(key, self, code.get(key), closing, refs, lambdas);
            }
            methods.put(key, new Method((flags & STATIC) != 0, (flags & NATIVE) != 0,
                    (flags & ABSTRACT) != 0, refs, lambdas));
        });
        if (!self.equals(c.getName()) || !Arrays.stream(c.getDeclaredMethods()).map(m -> m.getName())
                .collect(Collectors.toSet()).containsAll(methods.keySet().stream()
                        .map(m -> m.substring(0, m.indexOf('('))).filter(m -> !m.startsWith("<")).toList())) {
            throw new IOException("its class loader gives the file of another class, " + self);
        }
        pool = null;
        tags = null;
        bootstraps = null;
    }

    private interface Attribute {
        void read(String name, DataInputStream data) throws IOException;
    }

    private void attributes(DataInputStream in, Attribute reader) throws IOException {
        for (int n = in.readUnsignedShort(); n > 0; n--) {
            String name = (String) pool[in.readUnsignedShort()];
            byte[] data = in.readNBytes(in.readInt());
            reader.read(name, new DataInputStream(new ByteArrayInputStream(data)));
        }
    }

    /** Keeps strings as such and the indices and the kind of the other entries as arrays (JVMS 4.4). */
    private void readPool(DataInputStream in) throws IOException {
        int size = in.readUnsignedShort();
        pool = new Object[size];
        tags = new int[size];
        for (int i = 1; i < size; i++) {
            tags[i] = in.readUnsignedByte();
            switch (tags[i]) {
                case 1 -> pool[i] = in.readUTF();
                case 3, 4 -> in.readInt();
                case 5, 6 ->
                {
                    in.readLong();
                    i++;
                }
                case 7, 8, 16, 19, 20 -> pool[i] = new int[] {in.readUnsignedShort()};
                case 9, 10, 11, 12, 17, 18 -> pool[i] = new int[] {in.readUnsignedShort(), in.readUnsignedShort()};
                case 15 -> pool[i] = new int[] {in.readUnsignedByte(), in.readUnsignedShort()};
                default -> throw new IOException("unknown constant " + tags[i]);
            }
        }
    }

    private String name(int classIndex) {
        return (String) pool[((int[]) pool[classIndex])[0]];
    }

    private Ref member(Use use, int index) {
        int[] ref = (int[]) pool[index];
        int[] nameAndType = (int[]) pool[ref[1]];
        return new Ref(use, name(ref[0]), (String) pool[nameAndType[0]], (String) pool[nameAndType[1]]);
    }

    /**
     * The types that the handlers of the code catch, without the handlers that the compiler makes for a {@code try}
     * with resources: these close the resource and throw the same exception again.
     *
     * @return where these handlers call {@link Throwable#addSuppressed}
     */
    private Set<Integer> caught(byte[] code, List<int[]> table, List<Ref> refs) {
        Set<Integer> closing = new HashSet<>();
        Set<Integer> compiled = new HashSet<>();
        for (int[] h : table) {
            int second = h[3] == 0 || !THROWABLE.equals(name(h[3])) ? -1 : closes(code, h[2]);
            if (second >= 0 && table.stream().filter(x -> x[2] == second)
                    .allMatch(x -> x[0] >= h[2] && x[1] <= second && x[3] != 0 && THROWABLE.equals(name(x[3])))) {
                compiled.add(h[2]);
                compiled.add(second);
                int call = next(code, next(code, next(code, second)));
                closing.add(call);
            }
        }
        for (int[] h : table) {
            if (h[3] != 0 && !(THROWABLE.equals(name(h[3])) && compiled.contains(h[2]))) {
                refs.add(new Ref(Use.CATCH, name(h[3]), null, null));
            }
            if (h[3] == 0 && !throwsAgain(code, table, h[2], compiled)) {
                refs.add(new Ref(Use.HIDE, OBJECT, null, null));
            }
        }
        return closing;
    }

    /**
     * Whether each way through a handler that catches everything, as the compiler makes it for {@code finally} and
     * {@code synchronized}, ends with the exception that it caught. What its calls throw is not looked at. Handlers
     * inside it are followed too: those whose range begins after it.
     */
    private static boolean throwsAgain(byte[] code, List<int[]> table, int handler, Set<Integer> compiled) {
        Set<Integer> targets = targets(code);
        Set<Integer> caught = new HashSet<>(Set.of(local(code, handler, 58, 75)));
        Set<Integer> thrown = new HashSet<>();
        Set<Integer> seen = new HashSet<>();
        // Each with the instruction from which it was reached without a jump, or -1.
        Deque<int[]> open = new ArrayDeque<>(List.of(new int[] {handler, -1}));
        while (!open.isEmpty()) {
            int before = open.peek()[1];
            int at = open.remove()[0];
            if (!seen.add(at)) {
                continue;
            }
            for (int[] h : table) {
                if (h[0] > handler && h[0] <= at && at < h[1]) {
                    open.add(new int[] {h[2], -1});
                    if (h[3] == 0 || compiled.contains(h[2])) {
                        caught.add(local(code, h[2], 58, 75));
                    }
                }
            }
            int op = op(code, at);
            if (op < 0 || op >= 172 && op <= 177) {
                return false;
            }
            if (op == 191) {
                thrown.add(before < 0 || targets.contains(at) ? -1 : local(code, before, 25, 42));
                continue;
            }
            targets(code, at).forEach(t -> open.add(new int[] {t, -1}));
            if (op != 167 && op != 200 && op != 170 && op != 171) {
                // In front, so that an instruction is first reached from the one before it, if it can be.
                open.addFirst(new int[] {next(code, at), at});
            }
        }
        return !caught.contains(-1) && caught.containsAll(thrown);
    }

    /** Where the code can go on by a jump. */
    private static Set<Integer> targets(byte[] code) {
        Set<Integer> all = new HashSet<>();
        for (int at = 0; at < code.length; at = next(code, at)) {
            all.addAll(targets(code, at));
        }
        return all;
    }

    /** Where an instruction can jump. */
    private static List<Integer> targets(byte[] code, int at) {
        int op = op(code, at);
        if (op >= 153 && op <= 168 || op == 198 || op == 199) {
            return List.of(target(code, at));
        }
        if (op == 200 || op == 201) {
            return List.of(at + word(code, at + 1));
        }
        List<Integer> all = new ArrayList<>();
        if (op == 170 || op == 171) {
            int start = (at & ~3) + 4;
            all.add(at + word(code, start));
            for (int p = start + 12; p < next(code, at); p += op == 170 ? 4 : 8) {
                all.add(at + word(code, p));
            }
        }
        return all;
    }

    /**
     * The type of one of the two objects that an instruction compares.
     *
     * @param at where the comparison is
     * @param before where the instruction before it is
     * @param earlier where the one before that is
     * @return the declared type of the second, if a field, call or cast gives it; of the first, if a field, call or
     *     cast gives it and the second is a variable; {@code null} if it is the constant {@code null}, which has no
     *     identity; otherwise, and for an array, {@link Object}
     */
    private String compared(byte[] code, int at, int before, int earlier) {
        Set<Integer> targets = targets(code);
        if (targets.contains(at)) {
            return OBJECT;
        }
        return local(code, before, 25, 42) < 0 ? given(code, before)
                : targets.contains(before) ? OBJECT : given(code, earlier);
    }

    private String given(byte[] code, int at) {
        if (op(code, at) == 1) {
            return null;
        }
        String type = switch (op(code, at)) {
            case 178, 180 -> member(Use.FIELD, index(code, at)).descriptor();
            case 182, 183, 184, 185 -> member(Use.STATIC, index(code, at)).descriptor();
            case 192 -> "L" + name(index(code, at)) + ";";
            default -> "";
        };
        type = type.substring(type.indexOf(')') + 1);
        return type.startsWith("L") && !type.startsWith("L[") ? type.substring(1, type.length() - 1) : OBJECT;
    }

    /**
     * Whether a handler is {@code t = caught; [if (r != null)] r.close(); goto end; u = caught; t.addSuppressed(u);
     * end: throw t}, in which the part from {@code u} on is the handler of the call.
     *
     * @return where that second handler begins, or -1
     */
    private int closes(byte[] code, int at) {
        int thrown = local(code, at, 58, 75);
        int p = next(code, at);
        int resource = local(code, p, 25, 42);
        p = next(code, p);
        int end = -1;
        if (op(code, p) == 198) {
            end = target(code, p);
            p = next(code, p);
            if (local(code, p, 25, 42) != resource) {
                return -1;
            }
            p = next(code, p);
        }
        if (thrown < 0 || resource < 0 || op(code, p) != 182 && op(code, p) != 185) {
            return -1;
        }
        Ref close = member(Use.VIRTUAL, index(code, p));
        p = next(code, p);
        if (!(close.name() + close.descriptor()).equals("close()V") || op(code, p) != 167
                || end >= 0 && end != target(code, p)) {
            return -1;
        }
        end = target(code, p);
        int second = next(code, p);
        int other = local(code, second, 58, 75);
        p = next(code, second);
        int first = local(code, p, 25, 42);
        p = next(code, p);
        int added = local(code, p, 25, 42);
        p = next(code, p);
        if (other < 0 || first != thrown || added != other || op(code, p) != 182) {
            return -1;
        }
        Ref add = member(Use.VIRTUAL, index(code, p));
        p = next(code, p);
        return THROWABLE.equals(add.owner()) && add.name().equals("addSuppressed") && p == end
                && local(code, p, 25, 42) == thrown && op(code, next(code, p)) == 191 ? second : -1;
    }

    private static int op(byte[] code, int at) {
        return at < code.length ? code[at] & 0xff : -1;
    }

    private static int index(byte[] code, int at) {
        return (code[at + 1] & 0xff) << 8 | code[at + 2] & 0xff;
    }

    private static int target(byte[] code, int at) {
        return at + (short) index(code, at);
    }

    private static int next(byte[] code, int at) {
        return at < code.length ? at + length(code, at, op(code, at)) : at;
    }

    /** The variable of a load or store of a reference: by the instruction with an index, or one of the four short. */
    private static int local(byte[] code, int at, int general, int first) {
        int op = op(code, at);
        return op == general ? code[at + 1] & 0xff : op >= first && op < first + 4 ? op - first : -1;
    }

    /**
     * The class whose status the compiler's code {@code $assertionsDisabled = !X.class.desiredAssertionStatus()} asks.
     *
     * @param constant where the instruction before the call is
     * @param at where the call is
     * @return its name, or {@code null} if the code is another
     */
    private String asserts(String self, byte[] code, int constant, int at) {
        int index = op(code, constant) == 18 ? code[constant + 1] & 0xff
                : op(code, constant) == 19 ? index(code, constant) : 0;
        if (tags[index] != 7 || at + 14 > code.length || !Arrays.equals(Arrays.copyOfRange(code, at + 3, at + 11),
                new byte[] {(byte) 154, 0, 7, 4, (byte) 167, 0, 4, 3}) || op(code, at + 11) != 179) {
            return null;
        }
        Ref flag = member(Use.STATIC_FIELD, index(code, at + 11));
        return flag.owner().replace('/', '.').equals(self) && flag.name().equals("$assertionsDisabled") ? name(index)
                : null;
    }

    /**
     * Whether a call is that of {@code Enum.valueOf(E.class, name)} in the method {@code valueOf(String)} that the
     * compiler makes for the enum {@code E}. It initialises nothing: E has begun before its static method runs.
     */
    private boolean ofItsOwnEnum(String method, String self, byte[] code, int at) {
        int constant = op(code, 0) == 18 ? code[1] & 0xff : op(code, 0) == 19 ? index(code, 0) : 0;
        String type = self.replace('.', '/');
        return tags[constant] == 7 && name(constant).equals(type)
                && method.equals("valueOf(Ljava/lang/String;)L" + type + ";")
                && op(code, next(code, 0)) == 42 && next(code, next(code, 0)) == at
                && member(Use.STATIC, index(code, at)).equals(new Ref(Use.STATIC, "java/lang/Enum", "valueOf",
                "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Enum;"));
    }

    /** The references of the code (JVMS 6.5). */
    private void instructions(String method, String self, byte[] code, Set<Integer> closing, List<Ref> refs,
                              Map<String, List<Ref>> lambdas) {
        int before = 0;
        int earlier = 0;
        for (int at = 0; at < code.length; ) {
            int op = code[at] & 0xff;
            int index = at + 2 < code.length ? index(code, at) : 0;
            if (op == 182 && closing.contains(at)) {
                earlier = before;
                before = at;
                at += 3;
                continue;
            }
            if (op == 182 && method.equals("<clinit>()V") && member(Use.VIRTUAL, index).equals(STATUS)) {
                String asked = asserts(self, code, before, at);
                if (asked != null) {
                    // The class constant before it only serves to ask for the status, which initialises nothing.
                    refs.remove(refs.size() - 1);
                    refs.add(new Ref(Use.ASSERT, asked, null, null));
                    earlier = before;
                    before = at;
                    at += 3;
                    continue;
                }
            }
            switch (op) {
                case 18 -> constant(code[at + 1] & 0xff, refs, lambdas);
                case 19, 20 -> constant(index, refs, lambdas);
                case 165, 166 ->
                {
                    String type = compared(code, at, before, earlier);
                    if (type != null) {
                        refs.add(new Ref(Use.SAME, type, null, null));
                    }
                }
                case 178, 179 -> refs.add(member(Use.STATIC_FIELD, index));
                case 180, 181 -> refs.add(member(Use.FIELD, index));
                case 182, 185 -> refs.add(member(Use.VIRTUAL, index));
                case 183 -> refs.add(member(Use.SPECIAL, index));
                case 184 ->
                {
                    if (!ofItsOwnEnum(method, self, code, at)) {
                        refs.add(member(Use.STATIC, index));
                    }
                }
                case 186 -> dynamic(index, refs, lambdas);
                case 187 -> refs.add(new Ref(Use.NEW, name(index), null, null));
                default -> { }
            }
            earlier = before;
            before = at;
            at += length(code, at, op);
        }
    }

    private void constant(int index, List<Ref> refs, Map<String, List<Ref>> lambdas) {
        if (tags[index] == 17) {
            dynamic(index, refs, lambdas);
        } else {
            refs.addAll(given(index));
        }
    }

    /** What a constant that is no string or number refers to. */
    private List<Ref> given(int index) {
        return switch (tags[index]) {
            case 7 -> types(Use.CLASS, name(index).startsWith("[") ? name(index) : "L" + name(index) + ";");
            case 15 -> handle(index);
            case 16 -> types(Use.TYPE, name(index));
            default -> List.of();
        };
    }

    /** The classes in a descriptor, also those of the elements of arrays. */
    private static List<Ref> types(Use use, String descriptor) {
        List<Ref> all = new ArrayList<>();
        for (int at = descriptor.indexOf('L'); at >= 0; at = descriptor.indexOf('L', at)) {
            int end = descriptor.indexOf(';', at);
            all.add(new Ref(use, descriptor.substring(at + 1, end), null, null));
            at = end;
        }
        return all;
    }

    /** The bootstrap method and what it gets: method handles, of which the call can call any, and classes. */
    private void dynamic(int index, List<Ref> refs, Map<String, List<Ref>> lambdas) {
        int[] entry = (int[]) pool[index];
        String type = (String) pool[((int[]) pool[entry[1]])[1]];
        List<Ref> given = new ArrayList<>();
        for (int argument : bootstraps.get(entry[0])) {
            if (tags[argument] == 17) {
                dynamic(argument, given, lambdas);
            } else {
                given.addAll(given(argument));
            }
        }
        given.addAll(types(Use.TYPE, type));
        refs.addAll(given);
        if (given.stream().anyMatch(r -> r.owner().equals("java/lang/invoke/StringConcatFactory"))) {
            concatenated(type, refs);
        }
        lambdas.computeIfAbsent(type.substring(type.indexOf(')') + 1), k -> new ArrayList<>()).addAll(given);
    }

    /** The parameters of a descriptor that are no primitives. */
    private static void concatenated(String descriptor, List<Ref> refs) {
        for (int at = 1; descriptor.charAt(at) != ')'; at++) {
            int from = at;
            while (descriptor.charAt(at) == '[') {
                at++;
            }
            if (descriptor.charAt(at) == 'L') {
                at = descriptor.indexOf(';', at);
            }
            if (at > from) {
                boolean array = descriptor.charAt(from) == '[';
                refs.add(new Ref(Use.CONCAT, descriptor.substring(array ? from : from + 1, array ? at + 1 : at), null,
                        null));
            }
        }
    }

    private List<Ref> handle(int index) {
        int[] handle = (int[]) pool[index];
        List<Ref> all = new ArrayList<>(types(Use.TYPE, member(Use.STATIC, handle[1]).descriptor()));
        all.addAll(switch (handle[0]) {
            case 1, 3 -> List.of(member(Use.FIELD, handle[1]));
            case 2, 4 -> List.of(member(Use.STATIC_FIELD, handle[1]));
            case 6 -> List.of(member(Use.STATIC, handle[1]));
            case 7 -> List.of(member(Use.SPECIAL, handle[1]));
            case 8 -> List.of(member(Use.SPECIAL, handle[1]),
                    new Ref(Use.NEW, member(Use.SPECIAL, handle[1]).owner(), null, null));
            default -> List.of(member(Use.VIRTUAL, handle[1]));
        });
        return all;
    }

    private static int length(byte[] code, int at, int op) {
        if (op == 170 || op == 171) {
            int start = (at & ~3) + 4;
            return start - at + (op == 170 ? 12 + 4 * (word(code, start + 8) - word(code, start + 4) + 1)
                    : 8 + 8 * word(code, start + 4));
        }
        if (op == 196) {
            return (code[at + 1] & 0xff) == 132 ? 6 : 4;
        }
        if (op == 185 || op == 186 || op == 200 || op == 201) {
            return 5;
        }
        if (op == 197) {
            return 4;
        }
        if (op == 17 || op == 19 || op == 20 || op == 132 || op >= 153 && op <= 168 || op >= 178 && op <= 184
                || op == 187 || op == 189 || op == 192 || op == 193 || op == 198 || op == 199) {
            return 3;
        }
        return op == 16 || op == 18 || op >= 21 && op <= 25 || op >= 54 && op <= 58 || op == 169 || op == 188 ? 2 : 1;
    }

    private static int word(byte[] code, int at) {
        return (code[at] & 0xff) << 24 | (code[at + 1] & 0xff) << 16 | (code[at + 2] & 0xff) << 8 | code[at + 3] & 0xff;
    }
}
