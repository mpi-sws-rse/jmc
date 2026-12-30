package org.mpi_sws.jmc.mp.obligation;

import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.A;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.B;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.L;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.X;
import static org.mpi_sws.jmc.mp.obligation.Operation.receive;
import static org.mpi_sws.jmc.mp.obligation.Operation.send;

import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/** The programs and templates of TS.md, section 4. */
final class TsExamples {

    /** Apart from the machines, whose code may not make variables, also not in the initialiser of its class. */
    static final class Names {
        static final Answer PROVED = Answer.PROVED_UNDER_THE_ASSUMPTIONS;
        static final SymInt X = SymInt.variable("x");
        static final SymInt L = SymInt.variable("l");
        static final SymInt A = SymInt.variable("a");
        static final SymInt B = SymInt.variable("b");

        private Names() {}
    }

    private TsExamples() {}

    static SymInt n(long value) {
        return SymInt.of(value);
    }

    static StateMachine machine(Function<State, Operation> operation, BiFunction<State, Value, State> next) {
        return new StateMachine() {
            @Override
            public Operation operation(State s) {
                return operation.apply(s);
            }

            @Override
            public State next(State s, Value answer) {
                return next.apply(s, answer);
            }
        };
    }

    // ------------------------------------------------------------------ 4.1

    /** Sends {@code req}, waits for {@code ack}; {@code suffix} tells the clients of 4.2 apart. */
    static StateMachine client(String suffix) {
        return machine(s -> s.control().equals("S") ? send("Sv", Value.of("req" + suffix, s.get(0))) : receive("ack"),
                (s, v) -> {
                    if (s.control().equals("S")) {
                        return State.of("R", s.get(0));
                    }
                    Symbolic.check(v.get(0).eq(s.get(0)), "r = x");
                    return State.of("S", s.get(0).plus(1));
                });
    }

    static StateMachine server() {
        return machine(s -> s.control().equals("R") ? receive("req") : send("Cl", Value.of("ack", s.get(0))),
                (s, v) -> {
                    if (s.control().equals("A")) {
                        return State.of("R", s.get(0));
                    }
                    Symbolic.check(v.get(0).gt(s.get(0)), "m > l");
                    return State.of("A", v.get(0));
                });
    }

    static StateMachineProgram requestReply() {
        return StateMachineProgram.builder().process("Cl", State.of("S", n(1)), client(""))
                .process("Sv", State.of("R", n(0)), server()).build();
    }

    static Template t0(SymBool where) {
        return Template.named("T0").state("Cl", State.of("S", X)).state("Sv", State.of("R", L)).where(where).build();
    }

    static Template t1(SymBool where) {
        return Template.named("T1").state("Cl", State.of("R", X)).state("Sv", State.of("R", L))
                .pending("Sv", Value.of("req", X)).where(where).build();
    }

    static Template t2() {
        return Template.named("T2").state("Cl", State.of("R", X)).state("Sv", State.of("A", X)).build();
    }

    static Template t3() {
        return Template.named("T3").state("Cl", State.of("R", X)).state("Sv", State.of("R", X))
                .pending("Cl", Value.of("ack", X)).build();
    }

    static List<Template> requestReplyTemplates() {
        return List.of(t0(L.lt(X)), t1(L.lt(X)), t2(), t3());
    }

    // ------------------------------------------------------------------ 4.2

    static StateMachine serverOfTwo() {
        return machine(s -> switch (s.control()) {
            case "R" -> receive("req1", "req2");
            case "A1" -> send("C1", Value.of("ack", s.get(0)));
            default -> send("C2", Value.of("ack", s.get(1)));
        }, (s, v) -> {
            if (!s.control().equals("R")) {
                return State.of("R", s.data());
            }
            boolean first = v.kind().equals("req1");
            Symbolic.check(v.get(0).gt(s.get(first ? 0 : 1)), "m > l");
            return first ? State.of("A1", v.get(0), s.get(1)) : State.of("A2", s.get(0), v.get(0));
        });
    }

    static StateMachineProgram twoClients(boolean serverFirst) {
        StateMachineProgram.Builder b = StateMachineProgram.builder();
        State start = State.of("R", n(0), n(0));
        if (serverFirst) {
            b.process("Sv", start, serverOfTwo());
        }
        b.process("C1", State.of("S", n(1)), client("1")).process("C2", State.of("S", n(1)), client("2"));
        if (!serverFirst) {
            b.process("Sv", start, serverOfTwo());
        }
        return b.build();
    }

    /** The template of a pair of phases, for instance {@code "QD"}. */
    static Template phases(String pair) {
        List<SymInt> l = List.of(SymInt.variable("l1"), SymInt.variable("l2"));
        Template.Builder t = Template.named(pair);
        String server = "R";
        for (int i = 0; i < 2; i++) {
            SymInt x = SymInt.variable("x" + (i + 1));
            char phase = pair.charAt(i);
            t.state("C" + (i + 1), State.of(phase == 'I' ? "S" : "R", x));
            t.where(phase == 'I' || phase == 'Q' ? l.get(i).lt(x) : l.get(i).eq(x));
            if (phase == 'Q') {
                t.pending("Sv", Value.of("req" + (i + 1), x));
            } else if (phase == 'D') {
                t.pending("C" + (i + 1), Value.of("ack", x));
            } else if (phase == 'A') {
                server = "A" + (i + 1);
            }
        }
        return t.state("Sv", State.of(server, l)).build();
    }

    /** All pairs of phases whose sum of weights is 0 modulo {@code k}, without AA. */
    static List<Template> phasesModulo(int k) {
        Map<Character, Integer> weight = Map.of('I', 0, 'Q', 1, 'A', 2, 'D', 3);
        List<Template> out = new ArrayList<>();
        for (char p : "IQAD".toCharArray()) {
            for (char q : "IQAD".toCharArray()) {
                if ((p != 'A' || q != 'A') && (weight.get(p) + weight.get(q)) % k == 0) {
                    out.add(phases("" + p + q));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 4.3

    static StateMachineProgram token() {
        StateMachine p1 = machine(
                s -> s.control().equals("S") ? send("P2", Value.of("tok", s.get(0).plus(1))) : receive("tok"),
                (s, v) -> {
                    if (s.control().equals("S")) {
                        return State.of("R", s.get(0).plus(1));
                    }
                    Symbolic.check(v.get(0).eq(s.get(0)), "v = a");
                    return State.of("S", s.get(0));
                });
        StateMachine p2 = machine(s -> s.control().equals("S") ? send("P1", Value.of("tok", s.get(0))) : receive("tok"),
                (s, v) -> {
                    if (s.control().equals("S")) {
                        return State.of("R", s.get(0));
                    }
                    Symbolic.check(v.get(0).eq(s.get(0).plus(1)), "v = b + 1");
                    return State.of("S", v.get(0));
                });
        return StateMachineProgram.builder().process("P1", State.of("S", n(0)), p1)
                .process("P2", State.of("R", n(0)), p2).build();
    }

    static List<Template> tokenTemplates() {
        return List.of(
                Template.named("U0").state("P1", State.of("S", A)).state("P2", State.of("R", B)).where(A.eq(B)).build(),
                Template.named("U1").state("P1", State.of("R", A)).state("P2", State.of("R", B))
                        .pending("P2", Value.of("tok", A)).where(A.eq(B.plus(1))).build(),
                Template.named("U2").state("P1", State.of("R", A)).state("P2", State.of("S", B)).where(A.eq(B)).build(),
                Template.named("U3").state("P1", State.of("R", A)).state("P2", State.of("R", B))
                        .pending("P1", Value.of("tok", B)).where(A.eq(B)).build());
    }
}
