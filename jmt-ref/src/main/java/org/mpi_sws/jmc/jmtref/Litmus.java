package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parser for the Java litmus-test format of herd, restricted to plain and volatile accesses.
 *
 * <p>A test names its locations and, per thread, the handles through which the thread accesses
 * them; each thread is a block of statements; the test ends with a condition over the final
 * registers:
 *
 * <pre>
 * Java name
 * { x = 0; y = 0; 0:X=x; 0:Y=y; 1:X=x; 1:Y=y; }
 * Thread0 { int r1 = X.get(); Y.set(r1); }
 * Thread1 { int r2 = Y.getVolatile(); if (r2 == 1) { X.setVolatile(1); } }
 * exists (0:r1=1 /\ 1:r2=1)
 * </pre>
 *
 * <p>{@code get}/{@code getPlain} and {@code set}/{@code setPlain} are plain accesses;
 * {@code getVolatile}, {@code setVolatile} and {@code compareAndExchange} are volatile accesses.
 * A location must be accessed in one mode only, and that mode makes it plain or volatile.
 * Everything else (other access modes, fences, other read-modify-write methods, conditions over
 * memory) is rejected with {@link UnsupportedOperationException}.
 */
public final class Litmus {

  private static final Pattern TOKEN =
      Pattern.compile(
          "\\s*(/\\\\|\\\\/|&&|\\|\\||=>|<=|>=|!=|<>|==|[A-Za-z_][A-Za-z_0-9]*|[0-9]+|.)",
          Pattern.DOTALL);

  private final List<String> tokens = new ArrayList<>();
  private int pos;
  private final List<String> locs = new ArrayList<>();
  private final Map<String, Integer> locIndex = new HashMap<>();
  private final Map<Integer, Map<String, Integer>> handles = new HashMap<>();
  private final Map<Integer, Boolean> volatility = new HashMap<>();
  private final Map<Integer, Integer> initial = new HashMap<>();
  private int currentThread = -1;

  private Litmus(String body) {
    Matcher m = TOKEN.matcher(body);
    while (m.find()) {
      if (!m.group(1).isBlank()) {
        tokens.add(m.group(1));
      }
    }
  }

  /** Parses a litmus test. */
  public static Program parse(String text) {
    StringBuilder body = new StringBuilder();
    String name = null;
    for (String line : text.split("\n")) {
      int comment = line.indexOf("//");
      String code = comment < 0 ? line : line.substring(0, comment);
      if (name == null) {
        if (code.isBlank()) {
          continue;
        }
        if (!code.startsWith("Java")) {
          throw new IllegalArgumentException("expected 'Java <name>'");
        }
        name = code.substring(4).trim();
        continue;
      }
      body.append(code).append('\n');
    }
    if (name == null) {
      throw new IllegalArgumentException("empty test");
    }
    return new Litmus(body.toString()).test(name);
  }

  private Program test(String name) {
    expect("{");
    while (!peek("}")) {
      if (isInt(peek())) {
        int tid = Integer.parseInt(next());
        expect(":");
        String handle = next();
        expect("=");
        String loc = next();
        expect(";");
        handles.computeIfAbsent(tid, t -> new HashMap<>()).put(handle, location(loc));
      } else {
        String loc = next();
        expect("=");
        String value = next();
        expect(";");
        initial.put(location(loc), Integer.parseInt(value));
      }
    }
    expect("}");
    Map<Integer, List<Stmt>> byThread = new HashMap<>();
    while (peek() != null && peek().startsWith("Thread") && isInt(peek().substring(6))) {
      currentThread = Integer.parseInt(next().substring(6));
      byThread.put(currentThread, block());
    }
    List<List<Stmt>> threads = new ArrayList<>();
    for (int t = 0; t < byThread.size(); t++) {
      if (!byThread.containsKey(t)) {
        throw new IllegalArgumentException("thread identifiers are not 0.." + (byThread.size() - 1));
      }
      threads.add(byThread.get(t));
    }
    currentThread = -1;
    Expr condition = null;
    boolean universal = false;
    if (peek() != null) {
      String quantifier = next();
      if (!quantifier.equals("exists") && !quantifier.equals("forall")) {
        throw new IllegalArgumentException("unexpected '" + quantifier + "'");
      }
      universal = quantifier.equals("forall");
      expect("(");
      condition = formula();
      expect(")");
    }
    boolean[] isVolatile = new boolean[locs.size()];
    int[] init = new int[locs.size()];
    for (int x = 0; x < isVolatile.length; x++) {
      isVolatile[x] = volatility.getOrDefault(x, false);
      init[x] = initial.getOrDefault(x, 0);
    }
    return new Program(name, threads, locs, isVolatile, init, condition, universal);
  }

  private int location(String name) {
    return locIndex.computeIfAbsent(
        name,
        n -> {
          locs.add(n);
          return locs.size() - 1;
        });
  }

  private int access(String handle, boolean isVolatile) {
    Integer loc = handles.getOrDefault(currentThread, Map.of()).get(handle);
    if (loc == null) {
      throw new IllegalArgumentException("unknown handle " + currentThread + ":" + handle);
    }
    Boolean old = volatility.put(loc, isVolatile);
    if (old != null && old != isVolatile) {
      throw new UnsupportedOperationException("mixed access modes on " + locs.get(loc));
    }
    return loc;
  }

  private List<Stmt> block() {
    expect("{");
    List<Stmt> out = new ArrayList<>();
    while (!peek("}")) {
      out.add(statement());
    }
    expect("}");
    return out;
  }

  private Stmt statement() {
    String first = next();
    if (first.equals("if")) {
      expect("(");
      Expr cond = formula();
      expect(")");
      List<Stmt> thenBranch = block();
      List<Stmt> elseBranch = List.of();
      if (peek("else")) {
        next();
        elseBranch = block();
      }
      return new Stmt.If(cond, thenBranch, elseBranch);
    }
    if (first.equals("int")) {
      String reg = next();
      expect("=");
      if (pos + 1 < tokens.size() && tokens.get(pos + 1).equals(".")) {
        String handle = next();
        expect(".");
        String method = next();
        expect("(");
        Stmt s;
        switch (method) {
          case "get":
          case "getPlain":
            s = new Stmt.Load(reg, access(handle, false));
            break;
          case "getVolatile":
            s = new Stmt.Load(reg, access(handle, true));
            break;
          case "compareAndExchange":
            Expr expected = operand();
            expect(",");
            Expr update = operand();
            s = new Stmt.Cax(reg, access(handle, true), expected, update);
            break;
          default:
            throw new UnsupportedOperationException("method " + method);
        }
        expect(")");
        expect(";");
        return s;
      }
      Expr e = arithmetic();
      expect(";");
      return new Stmt.Assign(reg, e);
    }
    if (peek(".")) {
      next();
      String method = next();
      expect("(");
      boolean isVolatile;
      switch (method) {
        case "set":
        case "setPlain":
          isVolatile = false;
          break;
        case "setVolatile":
          isVolatile = true;
          break;
        default:
          throw new UnsupportedOperationException("method " + method);
      }
      Expr value = operand();
      expect(")");
      expect(";");
      return new Stmt.Store(access(first, isVolatile), value);
    }
    throw new UnsupportedOperationException("statement starting with " + first);
  }

  private Expr operand() {
    String t = next();
    return isInt(t) ? Expr.konst(Integer.parseInt(t)) : Expr.reg(t);
  }

  private Expr formula() {
    Expr left = disjunction();
    if (peek("=>")) {
      next();
      return Expr.bin(Expr.Op.IMP, left, formula());
    }
    return left;
  }

  private Expr disjunction() {
    Expr left = conjunction();
    while (peek("\\/") || peek("||")) {
      next();
      left = Expr.bin(Expr.Op.OR, left, conjunction());
    }
    return left;
  }

  private Expr conjunction() {
    Expr left = negation();
    while (peek("/\\") || peek("&&")) {
      next();
      left = Expr.bin(Expr.Op.AND, left, negation());
    }
    return left;
  }

  private Expr negation() {
    if (peek("~") || peek("not")) {
      next();
      return Expr.not(negation());
    }
    return atom();
  }

  private Expr atom() {
    if (peek("true")) {
      next();
      return Expr.konst(1);
    }
    if (peek("false")) {
      next();
      return Expr.konst(0);
    }
    int start = pos;
    try {
      Expr left = arithmetic();
      Expr.Op op = comparison(peek());
      if (op != null) {
        next();
        return Expr.bin(op, left, arithmetic());
      }
    } catch (IllegalArgumentException e) {
      // Not a comparison; a parenthesized formula follows.
    }
    pos = start;
    expect("(");
    Expr inner = formula();
    expect(")");
    return inner;
  }

  private static Expr.Op comparison(String t) {
    if (t == null) {
      return null;
    }
    switch (t) {
      case "<":
        return Expr.Op.LT;
      case "<=":
        return Expr.Op.LE;
      case ">":
        return Expr.Op.GT;
      case ">=":
        return Expr.Op.GE;
      case "!=":
      case "<>":
        return Expr.Op.NE;
      case "=":
      case "==":
        return Expr.Op.EQ;
      default:
        return null;
    }
  }

  private Expr arithmetic() {
    Expr left = bitXor();
    while (peek("|")) {
      next();
      left = Expr.bin(Expr.Op.BOR, left, bitXor());
    }
    return left;
  }

  private Expr bitXor() {
    Expr left = bitAnd();
    while (peek("^")) {
      next();
      left = Expr.bin(Expr.Op.BXOR, left, bitAnd());
    }
    return left;
  }

  private Expr bitAnd() {
    Expr left = sum();
    while (peek("&")) {
      next();
      left = Expr.bin(Expr.Op.BAND, left, sum());
    }
    return left;
  }

  private Expr sum() {
    Expr left = term();
    while (peek("+") || peek("-")) {
      Expr.Op op = next().equals("+") ? Expr.Op.ADD : Expr.Op.SUB;
      left = Expr.bin(op, left, term());
    }
    return left;
  }

  private Expr term() {
    Expr left = arithmeticAtom();
    while (peek("*")) {
      next();
      left = Expr.bin(Expr.Op.MUL, left, arithmeticAtom());
    }
    return left;
  }

  private Expr arithmeticAtom() {
    String t = next();
    if (t.equals("(")) {
      Expr inner = arithmetic();
      expect(")");
      return inner;
    }
    if (isInt(t)) {
      if (peek(":")) {
        next();
        return Expr.reg(Integer.parseInt(t), next());
      }
      return Expr.konst(Integer.parseInt(t));
    }
    if (!Character.isLetter(t.charAt(0)) && t.charAt(0) != '_') {
      throw new IllegalArgumentException("unexpected '" + t + "'");
    }
    if (currentThread < 0) {
      throw new UnsupportedOperationException("condition over memory location " + t);
    }
    return Expr.reg(t);
  }

  private static boolean isInt(String t) {
    return t != null && !t.isEmpty() && t.chars().allMatch(Character::isDigit);
  }

  private String peek() {
    return pos < tokens.size() ? tokens.get(pos) : null;
  }

  private boolean peek(String t) {
    return t.equals(peek());
  }

  private String next() {
    if (pos >= tokens.size()) {
      throw new IllegalArgumentException("unexpected end of test");
    }
    return tokens.get(pos++);
  }

  private void expect(String t) {
    String got = next();
    if (!got.equals(t)) {
      throw new IllegalArgumentException("expected '" + t + "' but found '" + got + "'");
    }
  }
}
