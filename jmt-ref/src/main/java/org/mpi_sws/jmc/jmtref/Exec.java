package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.List;

/**
 * A consistent execution of a program: a full execution graph together with a synchronization
 * order, with every component transported to keys.
 *
 * <p>A key identifies an action across executions of the same program: it is the
 * initialization event, or the tuple of thread, event type, location, and the number of earlier
 * events of the same thread with the same type and location. The actions are the memory events
 * and the thread events (start, join, and the first and last action of a started thread; for a
 * start or join the location is the other thread). The synchronization order relates volatile
 * accesses only; the thread events contribute synchronizes-with edges. Keys are numbered per program (key 0
 * is the initialization event), and sets of keys are bit masks.
 */
public final class Exec {

  /** Number of events, including the initialization event at index 0. */
  final int size;

  /** The key of each event. */
  final int[] keyOf;

  /** The event of each key, or -1 if the key is not an action of this execution. */
  final byte[] eventOf;

  /** The keys of all memory events (including the initialization event). */
  final long actions;

  /** The keys of reads (including updates). */
  final long reads;

  /** The keys of writes (including updates and the initialization event). */
  final long writes;

  /** The keys of reads whose source is not happens-before-earlier. */
  final long unjustified;

  /** For each event, the keys of its happens-before successors. */
  final long[] hb;

  /** For each event, the keys of its successors in the synchronization order. */
  final long[] so;

  /** For each event, the keys of the events it synchronizes with. */
  final long[] sw;

  /** For each event, the key of the write it reads from, or -1 if it is not a read. */
  final int[] source;

  /** For each event, the value it writes (meaningful for writes only). */
  final int[] value;

  /** For each event, the value it reads (meaningful for reads only). */
  final int[] valueRead;

  /**
   * The sufficient synchronization edges: synchronizes-with edges that are immediate
   * happens-before edges and not program-order edges, each encoded as {@code 64 * x + y} on keys.
   */
  final int[] ssw;

  /** The run of each thread; gives the final registers. */
  final ThreadRun[] runs;

  /** The thread of each event. */
  final int[] tid;

  Exec(
      ThreadRun[] runs,
      int[] keyOf,
      int[] tidOf,
      int[] typOf,
      int[] rf,
      int[] rd,
      int[] wr,
      long[] hbEv,
      long[] soEv,
      long[] swEv) {
    this.runs = runs;
    this.tid = tidOf;
    this.size = keyOf.length;
    this.keyOf = keyOf;
    this.eventOf = new byte[64];
    java.util.Arrays.fill(eventOf, (byte) -1);
    long acts = 0;
    long rds = 0;
    long wrs = 0;
    for (int e = 0; e < size; e++) {
      eventOf[keyOf[e]] = (byte) e;
      acts |= 1L << keyOf[e];
      if (e == 0 || ThreadRun.isWrite(typOf[e])) {
        wrs |= 1L << keyOf[e];
      }
      if (e != 0 && ThreadRun.isRead(typOf[e])) {
        rds |= 1L << keyOf[e];
      }
    }
    this.actions = acts;
    this.reads = rds;
    this.writes = wrs;
    this.hb = toKeys(hbEv);
    this.so = toKeys(soEv);
    this.sw = toKeys(swEv);
    this.source = new int[size];
    this.value = wr;
    this.valueRead = rd;
    long unj = 0;
    for (int e = 0; e < size; e++) {
      source[e] = rf[e] < 0 ? -1 : keyOf[rf[e]];
      if (rf[e] >= 0 && (hbEv[rf[e]] & (1L << e)) == 0) {
        unj |= 1L << keyOf[e];
      }
    }
    this.unjustified = unj;
    long[] pred = new long[size];
    for (int x = 0; x < size; x++) {
      for (int y = 0; y < size; y++) {
        if ((hbEv[x] & (1L << y)) != 0) {
          pred[y] |= 1L << x;
        }
      }
    }
    List<Integer> edges = new ArrayList<>();
    for (int x = 1; x < size; x++) {
      for (int y = 1; y < size; y++) {
        boolean isSw = (swEv[x] & (1L << y)) != 0;
        boolean immediate = (hbEv[x] & pred[y]) == 0;
        boolean isPo = tidOf[x] == tidOf[y] && x < y;
        if (isSw && immediate && !isPo) {
          edges.add(64 * keyOf[x] + keyOf[y]);
        }
      }
    }
    this.ssw = edges.stream().mapToInt(Integer::intValue).toArray();
  }

  private long[] toKeys(long[] rel) {
    long[] out = new long[size];
    for (int x = 0; x < size; x++) {
      long m = rel[x];
      long k = 0;
      while (m != 0) {
        int y = Long.numberOfTrailingZeros(m);
        m &= m - 1;
        k |= 1L << keyOf[y];
      }
      out[x] = k;
    }
    return out;
  }

  /** The happens-before successors of a key, or the empty set if it is not an action. */
  long hbOf(int key) {
    int e = eventOf[key];
    return e < 0 ? 0 : hb[e];
  }

  /** The synchronization-order successors of a key, or the empty set if it is not an action. */
  long soOf(int key) {
    int e = eventOf[key];
    return e < 0 ? 0 : so[e];
  }

  /** Whether the key pair is a synchronizes-with edge. */
  boolean isSw(int x, int y) {
    int e = eventOf[x];
    return e >= 0 && (sw[e] & (1L << y)) != 0;
  }

  /** Whether every read reads a happens-before-earlier write. */
  public boolean isWellBehaved() {
    return unjustified == 0;
  }

  /** The final value of a register, 0 if it was never assigned. */
  public int register(int tid, String reg) {
    return runs[tid].regs.getOrDefault(reg, 0);
  }

  /**
   * The edges frozen by a commit set: the sufficient synchronization edges {@code (x, y)} such
   * that {@code y} is committed or happens-before a committed key.
   */
  int[] frozen(long commit) {
    int count = 0;
    int[] tmp = new int[ssw.length];
    for (int edge : ssw) {
      int y = edge % 64;
      if ((((1L << y) | hbOf(y)) & commit) != 0) {
        tmp[count++] = edge;
      }
    }
    return java.util.Arrays.copyOf(tmp, count);
  }
}
