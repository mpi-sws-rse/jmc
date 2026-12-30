package org.mpi_sws.jmc.strategies.must;

import org.junit.jupiter.api.Test;

/**
 * Guards see the message objects of the program (DESIGN-A.md section 5, 4.8 (10); N5, N6): with roles, containers and
 * accessors, on every path, also for a receive that is revisited and read again in a popped graph. In all C5 cases
 * {@link C5Probe} also tests the identity of what a guard gets, and {@link C5Recorder} that of what is delivered.
 *
 * <p>Mutant killed: skip-10 (guards tested on copies).
 */
class C5PayloadTest {

    @Test
    void asyn() throws Exception {
        C5Jvm.expect(C5Cases.all("payload", C5Programs.PAYLOAD, "asyn"));
    }

    @Test
    void p2p() throws Exception {
        C5Jvm.expect(C5Cases.all("payload", C5Programs.PAYLOAD, "p2p"));
    }

    @Test
    void asynOff() throws Exception {
        C5Jvm.expectOff(C5Cases.all("payload", C5Programs.PAYLOAD, "asyn"));
    }

    @Test
    void p2pOff() throws Exception {
        C5Jvm.expectOff(C5Cases.all("payload", C5Programs.PAYLOAD, "p2p"));
    }
}
