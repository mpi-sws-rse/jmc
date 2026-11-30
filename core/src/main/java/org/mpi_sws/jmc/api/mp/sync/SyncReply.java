package org.mpi_sws.jmc.api.mp.sync;

import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

/** A reply of a sync object's process: it names the object that sent it, so that a caller takes only its own. */
interface SyncReply extends MpMessage {

    /**
     * The object's process.
     *
     * @return its id
     */
    Tid from();
}
