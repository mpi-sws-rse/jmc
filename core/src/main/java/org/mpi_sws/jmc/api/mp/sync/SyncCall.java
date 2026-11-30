package org.mpi_sws.jmc.api.mp.sync;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.function.Function;

/** The calls shared by the sync objects: one request, then the object's reply. */
final class SyncCall {

    private SyncCall() {}

    /**
     * Sends {@code request} to {@code object} and waits for the object's reply of type {@code type}: a receive whose
     * guard accepts only a {@code type} message from {@code object} (the guard reads the message and the captured
     * id only).
     */
    static <R extends SyncReply> R call(CommunicationModel model, Tid object, MpMessage request, Class<R> type) {
        Channel.send(model, object, request);
        return Channel.recv(model, type, r -> r.from().equals(object));
    }

    /** Creates a daemon, gives its body its own id, starts it, and returns the id. */
    static Tid daemon(Function<Tid, Runnable> body) {
        MpProcess.Pending p = MpProcess.createDaemon();
        Tid self = p.tid();
        p.start(body.apply(self));
        return self;
    }
}
