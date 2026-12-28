package org.mpi_sws.jmc.test.outside;

/** Static fields that a set-up and a check use, when the agent manages static initialization. */
public class OutsideManagedStaticsPrograms {

    /** Without a static initializer. */
    static class Plain {
        static int limit;
    }

    /** With one; it can be used outside a check only after a check. */
    static class Later {
        static int limit = 1;
    }

    static void setPlain() {
        Plain.limit = 5;
    }

    static int plain() {
        return Plain.limit;
    }

    static void setLater() {
        Later.limit = 5;
    }

    static int later() {
        return Later.limit;
    }
}
