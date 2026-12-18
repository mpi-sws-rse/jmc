package org.mpi_sws.jmc.jmtref;

/**
 * An expression over registers and constants.
 *
 * <p>Values are fixed-width two's-complement integers. Arithmetic is modulo {@code 2^omega},
 * bitwise operators act on the representation, comparisons and logical operators return 0 or 1,
 * and every value other than 0 is true.
 */
public final class Expr {

  /** Operators. */
  public enum Op {
    CONST,
    REG,
    ADD,
    SUB,
    MUL,
    BOR,
    BXOR,
    BAND,
    EQ,
    NE,
    LT,
    LE,
    GT,
    GE,
    AND,
    OR,
    IMP,
    NOT
  }

  /** Supplies register values. */
  public interface Env {
    /**
     * Returns the value of a register.
     *
     * @param tid the thread of the register, or -1 for the thread evaluating the expression
     * @param reg the register name
     */
    int get(int tid, String reg);
  }

  final Op op;
  final int konst;
  final int tid;
  final String reg;
  final Expr left;
  final Expr right;

  private Expr(Op op, int konst, int tid, String reg, Expr left, Expr right) {
    this.op = op;
    this.konst = konst;
    this.tid = tid;
    this.reg = reg;
    this.left = left;
    this.right = right;
  }

  public static Expr konst(int k) {
    return new Expr(Op.CONST, k, -1, null, null, null);
  }

  /** A register of the evaluating thread. */
  public static Expr reg(String name) {
    return new Expr(Op.REG, 0, -1, name, null, null);
  }

  /** A register of the given thread (used in conditions over final states). */
  public static Expr reg(int tid, String name) {
    return new Expr(Op.REG, 0, tid, name, null, null);
  }

  public static Expr bin(Op op, Expr left, Expr right) {
    return new Expr(op, 0, -1, null, left, right);
  }

  public static Expr not(Expr e) {
    return new Expr(Op.NOT, 0, -1, null, e, null);
  }

  /** Reduces {@code v} to a signed {@code omega}-bit value. */
  public static int norm(int v, int omega) {
    int shift = 32 - omega;
    return (v << shift) >> shift;
  }

  /** Evaluates this expression. */
  public int eval(Env env, int omega) {
    switch (op) {
      case CONST:
        return norm(konst, omega);
      case REG:
        return env.get(tid, reg);
      case NOT:
        return left.eval(env, omega) == 0 ? 1 : 0;
      default:
        break;
    }
    int a = left.eval(env, omega);
    int b = right.eval(env, omega);
    switch (op) {
      case ADD:
        return norm(a + b, omega);
      case SUB:
        return norm(a - b, omega);
      case MUL:
        return norm(a * b, omega);
      case BOR:
        return a | b;
      case BXOR:
        return a ^ b;
      case BAND:
        return a & b;
      case EQ:
        return a == b ? 1 : 0;
      case NE:
        return a != b ? 1 : 0;
      case LT:
        return a < b ? 1 : 0;
      case LE:
        return a <= b ? 1 : 0;
      case GT:
        return a > b ? 1 : 0;
      case GE:
        return a >= b ? 1 : 0;
      case AND:
        return (a != 0 && b != 0) ? 1 : 0;
      case OR:
        return (a != 0 || b != 0) ? 1 : 0;
      case IMP:
        return (a == 0 || b != 0) ? 1 : 0;
      default:
        throw new IllegalStateException("operator " + op);
    }
  }
}
