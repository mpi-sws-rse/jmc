package org.mpi_sws.jmc.strategies.must;

import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Y;
import static org.mpi_sws.jmc.strategies.must.S4Support.role;
import static org.mpi_sws.jmc.strategies.must.S4Support.row;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.S4Support.Body;
import org.mpi_sws.jmc.strategies.must.S4Support.Role;
import org.mpi_sws.jmc.strategies.must.S4Support.Row;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/** The programs of S4-TESTS.md with the numbers derived there by hand. */
final class S4Rows {

    static final Role R = role("R", w -> w.poll());
    static final Role S = role("S", w -> w.send("R"));
    static final Role P2 = role("P2", w -> {
        if (!w.eval(X.gt(0))) {
            w.send("P1");
        }
    });

    private S4Rows() {}

    static Role evals(String name, SymBool... fs) {
        return role(name, w -> {
            for (SymBool f : fs) {
                w.eval(f);
            }
        });
    }

    static Role sends(String name, String... to) {
        return role(name, w -> w.sendAll(to));
    }

    static Body pollEval(SymBool... fs) {
        return w -> {
            for (SymBool f : fs) {
                w.poll();
                w.eval(f);
            }
        };
    }

    static Body recvEval(SymBool f) {
        return w -> {
            w.recv();
            w.eval(f);
        };
    }

    static Row t1() {
        return row("T1", 4, 0, role("R", pollEval(X.gt(0))), S);
    }

    static Row as(String id, int complete, int blocked, Row r) {
        return new Row(id, complete, blocked, r.model(), r.base(), r.roles());
    }

    static List<Row> t() {
        Role w2 = evals("W", X.gt(0), X.lt(0));
        return List.of(t1(), t2(), row("T3", 6, 0, R, w2, S), row("T4", 6, 0, R, w2, role("S", w -> {
            w.eval(X.le(0));
            w.send("R");
        })), row("T5", 3, 0, role("R", w -> {
            S3Support.Msg m = w.poll();
            if (m != null && !w.eval(m.first().gt(0))) {
                w.fail("not positive");
            }
        }), role("W", w -> {
            if (w.eval(X.gt(0))) {
                w.send("R", X);
            }
        })));
    }

    static Row t2() {
        return row("T2", 3, 0, role("P1", pollEval(X.gt(0))), P2);
    }

    static Role sendIf(SymBool f) {
        return role("S", w -> {
            if (w.eval(f)) {
                w.send("R");
            }
        });
    }

    static List<Row> a() {
        Role w = evals("W", X.gt(0));
        return List.of(row("A1", 3, 0, R, w, sendIf(X.le(0))), row("A2", 3, 0, R, w, sendIf(X.gt(0))),
                as("A3", 2, 0, t1()).base(X.le(0)), as("A4", 2, 0, t1()).base(X.gt(0)),
                row("A5a", 2, 0, role("R", pollEval(X.times(2).eq(1))), S),
                row("A5b", 2, 0, role("R", pollEval(X.lt(X))), S),
                row("A6", 4, 0, evals("P", X.gt(0)), role("R", pollEval(X.gt(0))), S), row("A7", 4, 0, R, w,
                        role("Q", p -> {
                            p.eval(X.le(0));
                            p.send("S");
                        }), role("S", p -> {
                            p.recv();
                            p.send("R");
                        })), row("A8", 4, 0, role("R", p -> {
                            S3Support.Msg m = p.poll();
                            p.eval(m != null ? m.first().gt(0) : X.lt(0));
                        }), role("S", p -> p.send("R", X.plus(1)))), a9(), row("A10", 4, 0, R, w, role("S", p -> {
                            p.send("R");
                            p.eval(X.gt(0));
                        })), as("A11", 4, 0, t1()).model(CommunicationModel.P2P),
                as("T1", 4, 0, t1()).model(CommunicationModel.CD));
    }

    static Row a9() {
        return row("A9", 6, 0, role("R", p -> {
            p.poll();
            p.eval(X.gt(0));
            p.poll();
        }), S);
    }

    static List<Row> b() {
        SymInt x = X;
        return List.of(row("B1", 6, 0, R, evals("W", x.lt(0), x.gt(0)), S),
                row("B2", 12, 0, R, evals("W", x.gt(0), Y.gt(0), x.plus(Y).le(0)), S),
                row("B3a", 2, 0, R, evals("W", x.gt(0), x.lt(1)), S).base(x.le(0)),
                row("B3b", 4, 0, R, evals("W", x.gt(0), x.lt(0)), S).base(x.le(0)),
                row("B4", 8, 0, R, role("W", w -> w.eval(w.eval(x.gt(0)) ? x.gt(1) : x.lt(-1))), S), b5(),
                row("B6", 8, 0, R, evals("W1", x.gt(2)), role("S", w -> {
                    w.eval(x.gt(0));
                    w.recv();
                    w.send("R");
                }), evals("W2", x.gt(1)), sends("G", "S")),
                row("B8", 4, 0, R, evals("W", x.gt(0), x.gt(0), x.gt(0).not()), S),
                row("B9", 2, 0, R, evals("W", x.gt(0), x.lt(0)), S).base(x.eq(0)),
                row("B10", 4, 0, R, evals("W", x.gt(0), x.lt(0)), S).base(x.ge(0)));
    }

    static Row b5() {
        return row("B5", 8, 0, R, role("W1", w -> {
            // The payload says what the sender's condition was.
            boolean positive = w.recv().first().value().signum() > 0;
            w.eval(positive ? X.gt(1) : X.lt(-1));
        }), role("W2", w -> w.send("W1", SymInt.of(w.eval(X.gt(0)) ? 1 : 0))), role("S", w -> {
            w.recv();
            w.send("R");
        }), sends("G", "S"));
    }

    static Row b7(int n, boolean up) {
        return row("B7-" + n + (up ? "-up" : "-down"), 2 * (n + 1), 0, R, evals("W", IntStream.range(0, n)
                .mapToObj(i -> X.gt(up ? i : n - 1 - i)).toArray(SymBool[]::new)), S);
    }

    static List<Row> c() {
        List<Row> l = new ArrayList<>(List.of(row("C1", 6, 0, role("R", w -> {
            w.poll();
            if (w.choose(2) == 1) {
                w.eval(X.gt(0));
            }
        }), S), row("C2", 8, 0, role("R", w -> {
            w.poll();
            w.eval(w.choose(2) == 0 ? X.gt(0) : X.lt(0));
        }), S), row("C3", 6, 0, R, role("W", w -> {
            if (w.eval(X.gt(0))) {
                w.choose(2);
            }
        }), S), row("C4", 4, 0, sends("A", "R"), role("R", recvEval(X.gt(0))), sends("B", "R")),
                row("C5", 6, 0, sends("A", "R"), role("R", recvEval(X.gt(0))), sends("B", "R"), sends("C", "R")),
                row("C6", 4, 0, role("A", w -> w.send("R", X)), role("R", w -> w.eval(w.recv().first().gt(0))),
                        role("B", w -> w.send("R", Y))),
                row("C7", 8, 0, role("A", w -> w.send("R", X)), role("R", w -> {
                    SymInt m = w.recv().first();
                    w.eval(m.gt(0));
                    w.eval(w.recv().first().gt(m));
                }), role("B", w -> w.send("R", Y))),
                row("C8", 8, 0, R, sends("A", "W"), sends("B", "W"), role("W", recvEval(X.gt(0))), S),
                row("C9", 8, 0, R, role("A", w -> {
                    w.recv();
                    w.sendAll("W", "R");
                }), sends("B", "W"), role("W", recvEval(X.gt(0))), sends("G", "A")),
                row("C10", 8, 0, R, role("Q", pollEval(X.gt(0))), role("S", w -> {
                    w.send("Q");
                    w.eval(X.le(0));
                    w.send("R");
                }))));
        l.addAll(List.of(row("C11", 6, 0, role("R", w -> {
            if (w.poll() != null) {
                w.send("Q");
            }
        }), role("Q", pollEval(X.gt(0))), S), row("C12", 6, 0, R, role("W", w -> {
            if (w.eval(X.gt(0))) {
                w.send("Q");
            }
        }), role("Q", w -> w.poll()), S), c13(), row("C14", 21, 0, role("R", pollEval(X.gt(0), X.gt(1))),
                sends("S1", "R"), sends("S2", "R"))));
        return l;
    }

    static Row c13() {
        return row("C13", 14, 0, role("R", w -> {
            w.poll();
            w.eval(X.gt(0));
            w.poll();
        }), sends("S", "R", "R"));
    }

    static Row c15(int k) {
        List<Role> l = new ArrayList<>(List.of(role("R", pollEval(X.gt(0)))));
        IntStream.range(0, k).forEach(i -> l.add(sends("S" + i, "R")));
        return row("C15-" + k, 2 * (k + 1), 0, l.toArray(Role[]::new));
    }

    static List<Row> d() {
        return List.of(row("D1", 2, 3, R, role("W", w -> w.assume(X.gt(2))), sendIf(X.gt(0))),
                row("D2", 2, 2, R, role("W", w -> w.assume(X.gt(0))), S),
                row("D3", 2, 1, R, evals("W", X.gt(0)), role("S", w -> {
                    w.assume(X.le(0));
                    w.send("R");
                })), row("D4", 1, 1, role("P1", recvEval(X.gt(0))), P2),
                row("D6", 3, 0, role("P1", w -> {
                    S3Support.Msg m = w.poll();
                    if (w.eval(X.gt(0)) && m != null) {
                        w.fail("contradiction");
                    }
                }), P2));
    }

    /** The assertion fails only in an execution that a revisit finds. */
    static Row d5() {
        return row("D5", 4, 0, role("R", w -> {
            S3Support.Msg m = w.poll();
            if (!w.eval(X.gt(0)) && m != null) {
                w.fail("late");
            }
        }), S);
    }

    static Row d7() {
        return row("D7", 4, 0, role("R", w -> {
            w.poll();
            if (!w.eval(X.gt(0))) {
                w.fail("recorded");
            }
        }), S);
    }

    static List<Row> e() {
        return List.of(row("E1", 12, 0, role("R1", pollEval(X.gt(0))), role("R2", pollEval(X.gt(1))),
                sends("S1", "R1"), sends("S2", "R2")),
                row("E2", 6, 0, R, evals("W", X.gt(0)), evals("W2", X.lt(0)), evals("W3", X.eq(0)), S),
                row("E3", 12, 0, R, evals("W", X.gt(0)), evals("W2", Y.gt(0)), evals("W3", X.gt(Y)), S),
                row("E4", 8, 0, R, evals("W", X.gt(0)), role("S", w -> {
                    w.eval(Y.gt(0));
                    w.send("R");
                }), evals("V", X.gt(0).and(Y.gt(0)).or(X.gt(0).not().and(Y.gt(0).not())))));
    }

    private static final SymInt X1 = SymInt.variable("x1");
    private static final SymInt X2 = SymInt.variable("x2");
    private static final SymInt L1 = SymInt.variable("l1");
    private static final SymInt L2 = SymInt.variable("l2");

    private static void afterTheRequest(S4Support.W w) {
        if (w.eval(w.recv().first().eq(X1))) {
            w.send("Sv", X1.plus(1));
        }
    }

    private static Row k1(String id, int complete, int blocked) {
        return row(id, complete, blocked, role("C1", w -> {
            w.send("Sv", X1);
            afterTheRequest(w);
        }), role("C2", w -> w.send("Sv", X2)), role("Sv", w -> {
            S3Support.Msg m = w.recv();
            boolean one = w.name(m).equals("C1");
            if (!w.eval(m.first().gt(one ? L1 : L2))) {
                return;
            }
            w.send(one ? "C1" : "C2", m.first());
            S3Support.Msg n = w.recv();
            boolean oneAgain = w.name(n).equals("C1");
            w.eval(n.first().gt(one == oneAgain ? m.first() : oneAgain ? L1 : L2));
        }));
    }

    private static Row k3(String id, int complete, int blocked) {
        return row(id, complete, blocked, role("Sv", w -> {
            S3Support.Msg m = w.recv();
            w.eval(m.first().gt(w.name(m).equals("C1") ? L1 : L2));
        }), role("E", w -> {
            w.send("C1", X1);
            w.send("Sv", X2);
        }), role("C1", S4Rows::afterTheRequest), role("C2", w -> w.recv()));
    }

    static List<Row> k() {
        return List.of(k1("K1", 2, 1).base(L1.lt(X1).and(L2.lt(X2))), k1("K2", 3, 4),
                k3("K3", 0, 2).base(L1.eq(X1).and(L2.lt(X2))), k3("K4", 0, 4),
                k3("K5", 0, 2).base(L1.eq(X1).and(L2.ge(X2))), row("K6", 17, 0, role("Sv", w -> {
                    for (int i = 0; i < 2; i++) {
                        S3Support.Msg m = w.poll();
                        if (m != null) {
                            w.eval(m.first().gt(0));
                        }
                    }
                }), role("E", w -> {
                    w.send("Sv", X);
                    w.send("Sv", Y);
                })));
    }

    static List<Row> f() {
        return List.of(row("F3", 4, 0, R, evals("W", X.gt(0)), role("S", w -> {
            w.eval(X.le(0));
            w.send("R");
        })), row("F6b", 3, 0, role("P1", w -> {
            w.eval(X.gt(0));
            w.poll();
        }), P2), f7(), row("F9b", 3, 0, role("R", w -> {
            S3Support.Msg m = w.poll();
            if (m != null) {
                w.eval(m.first().gt(0));
            }
        }), role("S", w -> w.send("R", X))), row("F10", 8, 0, R, evals("W", X.gt(0), Y.gt(0)), role("S", w -> {
            w.eval(X.le(0));
            w.eval(Y.le(0));
            w.send("R");
        })), u6());
    }

    static Row f7() {
        return row("F7", 4, 0, role("P1", pollEval(X.gt(0))), role("P2", w -> {
            if (!w.eval(X.gt(0))) {
                w.sendAll("P1", "P1");
            }
        }));
    }

    static Row u6() {
        return row("U6", 9, 0, role("R", pollEval(X.gt(0), X.gt(1))), S);
    }

    /** All rows with up to four processes and up to three conditions in one process, for the oracle. */
    static List<Row> small() {
        List<Row> l = new ArrayList<>(t());
        l.addAll(a());
        l.addAll(b());
        l.addAll(List.of(b7(1, true), b7(2, true), b7(3, false)));
        l.addAll(c());
        l.addAll(d());
        l.addAll(e());
        l.addAll(f());
        return l;
    }
}
