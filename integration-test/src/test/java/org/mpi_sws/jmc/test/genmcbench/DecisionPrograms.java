package org.mpi_sws.jmc.test.genmcbench;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import java.util.List;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.test.synth.big0.Data;
import org.mpi_sws.jmc.test.synth.big0.ThreadFour;
import org.mpi_sws.jmc.test.synth.big0.ThreadOne;
import org.mpi_sws.jmc.test.synth.big0.ThreadThree;
import org.mpi_sws.jmc.test.synth.big0.ThreadTwo;
import org.mpi_sws.jmc.test.mp.MpTestMessages.Val;

/**
 * Program bodies run by {@link DecisionSequenceChecks} (instrumented, unlike that class): copies of
 * the program of {@code MpBlockingAndGuardTest.twoChildrenParkedWhileMainAwaits_mainBlocksAtTheFirstAwait}
 * (without its counters), of {@code EstimationTacasTest.big0}, and a message-passing program that
 * delivers values: a nondeterministic choice as in {@code MpApiWiringTest.nondet_isAnsweredByTheStrategy}
 * and one message sent by a spawned process to main.
 */
public final class DecisionPrograms {

    private DecisionPrograms() {}

    /** Two spawned processes parked on a receive nobody answers, while main awaits them. */
    public static void mpTwoChildrenParked() {
        Runnable park = () -> {
            try {
                Channel.recv(CommunicationModel.ASYN);
            } catch (JmcUnsupportedEventException e) {
                // woken at reset
            }
        };
        MpProcess.Handle first = MpProcess.spawn("p1", park);
        MpProcess.Handle second = MpProcess.spawn("p2", park);
        first.await();
        second.await();
    }

    /** A nondeterministic choice of three values, then one message from a spawned process. */
    public static void mpValues() {
        Nondet.choose(List.of(10, 20, 30));
        Tid main = MpProcess.self();
        MpProcess.Handle child = MpProcess.spawn("sender",
                () -> Channel.send(CommunicationModel.ASYN, main, new Val(Nondet.chooseIndex(2))));
        Channel.recv(CommunicationModel.ASYN);
        child.await();
    }

    /** Four threads over one shared {@code Data}, started and joined by main. */
    public static void big0() {
        Data data = new Data();
        ThreadFour threadFour = new ThreadFour(data);
        ThreadThree threadThree = new ThreadThree(data);
        ThreadTwo threadTwo = new ThreadTwo(data);
        ThreadOne threadOne = new ThreadOne(data);
        threadFour.start();
        threadThree.start();
        threadTwo.start();
        threadOne.start();
        try {
            threadOne.join();
            threadTwo.join();
            threadThree.join();
            threadFour.join();
        } catch (InterruptedException e) {
            // as in the original program
        }
    }
}
