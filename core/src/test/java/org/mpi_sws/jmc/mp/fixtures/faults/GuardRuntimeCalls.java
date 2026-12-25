package org.mpi_sws.jmc.mp.fixtures.faults;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.util.List;
import java.util.function.Predicate;

/**
 * A receive whose guard makes one runtime call: main spawns {@code b} then {@code a} and awaits both; {@code b}
 * receives a {@code V} under the guard of the variant, {@code a} sends {@code V(1)} to {@code b} and then, in every
 * variant but {@code nondetOne}, receives a message nobody sends. Under {@code must}, {@code b} is parked first; once
 * {@code a} has sent and is parked in its own receive, no task is runnable, and {@code b}'s guard first runs inside
 * the scheduling step of {@code a}'s receive (a pausing yield of {@code a}), where there is no current task. In
 * {@code nondetOne}, whose guard accepts, {@code a} ends after its send, and the guard runs in the step of {@code
 * a}'s end. The guard's call:
 * <ul>
 *   <li>{@code recv}: {@code Channel.recv(model, V.class)};</li>
 *   <li>{@code tryRecv}: {@code Channel.tryRecv(model)};</li>
 *   <li>{@code nondet}: {@code Nondet.chooseBoolean()} (two options: an event);</li>
 *   <li>{@code nondetOne}: {@code Nondet.chooseIndex(1)} (one option: no runtime call, the guard accepts; the
 *       control);</li>
 *   <li>{@code assume}: {@code MpProcess.assume(false)};</li>
 *   <li>{@code spawn}: {@code MpProcess.spawn} of an empty process;</li>
 *   <li>{@code access}: {@code JmcRuntimeUtils.readEvent}, the call an instrumented field read makes;</li>
 *   <li>{@code check}: {@code JmcAssert.check(false, "guard check")}, the run not summarising failed assertions;</li>
 *   <li>{@code runMain}: {@code MpProcess.runMain} of an empty body.</li>
 * </ul>
 * Argument: {@code GuardRuntimeCalls:<variant>}.
 */
public final class GuardRuntimeCalls implements Runnable {

    /** The message. */
    public record V(int x) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;

    private final String variant;

    /**
     * Creates the fixture.
     *
     * @param args the variant
     */
    public GuardRuntimeCalls(String... args) {
        this.variant = args[0].trim();
        if (!List.of("recv", "tryRecv", "nondet", "nondetOne", "assume", "spawn", "access", "check",
                "runMain").contains(variant)) {
            throw new IllegalArgumentException("unknown variant " + variant);
        }
    }

    @Override
    public void run() {
        Predicate<V> guard = switch (variant) {
            case "recv" -> v -> Channel.recv(M, V.class) != null;
            case "tryRecv" -> v -> Channel.tryRecv(M).isEmpty();
            case "nondet" -> v -> Nondet.chooseBoolean() || true;
            case "nondetOne" -> v -> Nondet.chooseIndex(1) == 0;
            case "assume" -> v -> {
                MpProcess.assume(false);
                return true;
            };
            case "spawn" -> v -> MpProcess.spawn("c", () -> {}) != null;
            case "access" -> v -> {
                JmcRuntimeUtils.readEvent("GuardRuntimeCalls", "variant", "Ljava/lang/String;", this);
                return true;
            };
            case "check" -> v -> {
                JmcAssert.check(false, "guard check");
                return true;
            };
            case "runMain" -> v -> {
                MpProcess.runMain(() -> {});
                return true;
            };
            default -> throw new IllegalStateException(variant);
        };
        MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.recv(M, V.class, guard));
        boolean park = !variant.equals("nondetOne");
        MpProcess.Handle a = MpProcess.spawn("a", () -> {
            Channel.send(M, b.tid(), new V(1));
            if (park) {
                Channel.recv(M, V.class);
            }
        });
        b.await();
        a.await();
    }
}
