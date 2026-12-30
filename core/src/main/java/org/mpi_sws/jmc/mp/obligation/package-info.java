/**
 * Proofs of message-passing programs by {@code K}-inductive sets of configurations that the user gives as templates
 * with integer parameters (theorem TS-a).
 *
 * <p>A program is given in state-machine form ({@link org.mpi_sws.jmc.mp.obligation.StateMachineProgram}): each process
 * has declared states, and each of its steps is one operation, a send, a receive or a choice, and a local computation
 * that gives the next state. A {@link org.mpi_sws.jmc.mp.obligation.Template} describes a set of configurations: a
 * state of each process, the messages in flight, and a constraint on the parameters. {@link
 * org.mpi_sws.jmc.mp.obligation.ObligationRunner} decides whether the start is in a template and whether, from every
 * instance of every template, each {@code K} steps lead to an instance of a template again and no fewer steps lead to a
 * failed assertion. Then no execution of the program, of any length, has a failed assertion.
 *
 * <p>For each template and each distribution of {@code K} steps to the processes, the runner explores one bounded
 * program with the strategy {@code must} and symbolic conditions. The communication model is {@code asyn}. An
 * obligation that fails is no bug of the program: the template instance it starts from may be unreachable.
 *
 * <p><b>Assumption.</b> The operation and the next state are functions of the state and the answer: the code of a
 * process uses no random value, no clock, no thread and no field that changes. Before any run the code is searched for
 * calls that break this, and the program is refused if it has one ({@code CodeScan}). A run in which the code raises an
 * event of the runtime ({@code JmcRandom}, shared memory, locks, threads), makes a call that JMC refuses, or gives two
 * results for the same arguments, is no proof either. The rest cannot be seen, and a proof of a program that violates
 * the assumption can be wrong. Therefore the text of {@link
 * org.mpi_sws.jmc.mp.obligation.Answer#PROVED_UNDER_THE_ASSUMPTIONS} states it.
 */
package org.mpi_sws.jmc.mp.obligation;
