#!/usr/bin/env python3
"""Grep gate: a text scan of the program code that a strategy can run inside a scheduling step,
which runs on a program thread under the scheduler lock.

Usage:
    guard-grep.py <repository-root> [--extra <dir>]... [--sanity] [--tsv <file>]
                  [--unfollowed-tsv <file>]

The code scanned is the program code that the must strategy runs while it chooses the next task:
receive guards, the message classes whose accessors, constructors, iterators and hashCode the
strategy's tid mapping calls when a guard is evaluated, and the program exception classes that a
guard throws (their methods run in the scheduler's failure log), each with every project method it
reaches (below). The scan looks for tokens of six classes:

  thread-state      getState, WAITING, isAlive, isInterrupted, join (String.join is reported too)
  thread-identity   currentThread, ThreadLocal, Thread
  monitor-lock      synchronized, wait, notify, Lock/...Lock, lock(, tryLock, lockInterruptibly,
                    Condition, await
  blocking          sleep, park, take, put, offer, poll, get( (any receiver: Future.get is not told
                    apart), acquire, exchange, CountDownLatch, Semaphore, CyclicBarrier, Exchanger,
                    BlockingQueue, waitFor, onSpinWait
  io                java.io, java.nio, File, Files, Path, Socket, InputStream, OutputStream, Reader,
                    Writer, System.out/err/in, URL, HttpClient
  jmc-concurrency   Channel, Monitors, MpProcess, Nondet, JmcRuntime, JmcRuntimeUtils, JmcAssert,
                    java.util.concurrent, Atomic*, and the mutators of the JDK's atomics and adders
                    (incrementAndGet, getAndSet, compareAndSet, accumulateAndGet, updateAndGet,
                    lazySet, ..., and .increment(), .decrement(), .accumulate( of LongAdder and
                    LongAccumulator; a program method of one of these names matches too)

Files: every .java file under agent/src, core/src, gradle-plugin/src, integration-test/src and
examples/ of the repository, and under each --extra directory (program sources outside the
repository). Comments and string literals are blanked before matching (lengths and line breaks are
kept, so line numbers are those of the file).

1. Guard spans. A span is the argument list of each recv/tryRecv/recvNotified/recvAny/recvWhere
   call (without the receive call itself) up to its closing parenthesis, or each Predicate<...>
   declaration up to its ';' (a method returning a Predicate: its body; BiPredicate<...> is
   matched too). Predicate spans whose type argument is not a message
   type are listed with their type argument, so that predicates over other values (for example an
   OS Process) can be told apart from receive guards.
2. Message classes. Every class, record, interface or enum whose extends/implements names
   MpMessage or, transitively, such a type that its file can see under that name (the same file
   or package, or an import naming it; generic bounds removed first), plus the types named
   in their record components (resolved in the same file, else the same package, else an import
   naming it), transitively, and every type that extends or implements such a component type, or
   such a subtype, at any depth, and can see its direct supertype under that name (an
   interface-typed component holds its implementers, also through sub-interfaces). Scanned: each
   type's whole body.
3. Exception classes. Every program class that extends Throwable (transitively, through the JDK
   names Throwable, Exception, Error, RuntimeException, AssertionError, IllegalStateException,
   IllegalArgumentException, UnsupportedOperationException, through any other supertype name that
   ends in Exception or Error and is not declared in the tree, or through a program class) and is
   created with "new" inside a scanned body. Scanned: its body; its overrides of getMessage,
   getLocalizedMessage, toString, getCause and fillInStackTrace are listed.

Reached methods. From every scanned body, calls are followed to project method bodies, to a fixed
point:
  - m(...) unqualified: the methods m of the enclosing types and their supertypes, else of a
    single static import (import static T.m;), else of the same file;
  - Type.m(...) and Type::m with Type a project type that the file can see: the methods m of Type;
  - new Type(...) with Type a project type that the file can see: the constructors of Type;
  - expr.m(...) and expr::m (the receiver's type is not known): every method m of the same file,
    of the caller's program (its package; for an --extra tree, the whole tree) and of the message
    and exception types of the caller's tree; in JMC code, of the same file.
  Source trees: each --extra directory, core/src/main, core/src/test and integration-test/src.
  A callee in the caller's tree is followed. A program's callee in JMC (core/src/main) is
  followed when it lies in JMC's API and runtime packages (org/mpi_sws/jmc/api/ and
  org/mpi_sws/jmc/runtime/: JmcAssert, JmcRuntimeUtils, Channel, MpThread, JmcRuntime, ...), and
  from there calls are followed within those packages, by the same rules. Calls of JDK methods
  are not followed. Every other call not followed is listed with its call sites: a callee in
  another JMC package (strategies, checker, ...) as LIBRARY; a callee in another source tree as
  CROSS-TREE; an expr.m call with candidates outside the followed files as UNFOLLOWED, one line
  per call site, with the number of candidates not followed, how many of them are of a type the
  caller can name, and the first candidates' files, each marked "+" or "-". A candidate is "+"
  when the caller's file names its type, a supertype of it that declares the method, or a
  subtype of it; "-" otherwise. The mark is a hint for the triage, not a proof: a "-" candidate
  can still be the callee when the receiver's type is not written in the caller's file (a chained
  call, a var, a field inherited from a class of another file, a lambda parameter of an inferred
  type), and a receiver typed by a JDK interface can hold any project implementer. A
  program type of another tree, or one named only through a JMC supertype, is "-".

Fixtures. Files whose text holds a line "// GATE-FIXTURE <class>" (or "<class> via <Type>") are
planted fixtures: their hits are printed as FIXTURE-HIT and not counted as gate hits; each fixture
must have a hit of its class whose origin is the fixture's file (with "via <Type>": in the file of
Type). A fixture without one is printed as "FIXTURE MISSED" and the exit status is 1 (not with
--sanity, whose pattern does not search the fixtures' tokens).

Printed: one line per hit, "<section> <class> <file>:<line> <context> [<token>] <source line>",
where <context> names the origin (guard span, message class or exception class) and, for a reached
body, the chain to it; then the fixture hits, the LIBRARY and CROSS-TREE calls, the record
components whose type could not be resolved (UNRESOLVED-COMPONENT), the UNFOLLOWED call sites,
the fixture results, and counts per source tree. With --tsv, one row per distinct hit line (file
and line) is also written to <file>: token classes, tokens, sections, the shortest chain, the
number of origins and of source trees, the source line and every origin. With --unfollowed-tsv,
one row per UNFOLLOWED call site is written to <file>: the site, the name, the candidates not
followed (all of them, marked + or -) and every origin whose scanned or reached body holds the
site.
A summary per section goes to standard error. With --sanity, the same scans run with a pattern that
matches known impure but non-blocking code (counters, list appends, throws, instrumented reads),
to show that the parser reaches the code it should.

Not seen: guards built by reflection; lambdas held in a variable whose declared type is not
Predicate<...>; the calls listed as LIBRARY, CROSS-TREE and UNFOLLOWED; calls through interfaces
of the JDK (a project Comparator or Iterator passed to a JDK method is followed only if its own
body is reached otherwise); an unqualified call m(...) that resolves through a static on-demand
import (import static T.*;) of a project type: it is neither followed nor listed; field reads
(only calls are followed); dynamic dispatch is approximated by name, so the reached set is an
over-approximation within a tree; JDK code.
"""
import os
import re
import sys

CLASSES = [
    ("thread-state", r"getState\(|\bWAITING\b|isAlive|isInterrupted|\bjoin\(|join1\("),
    ("thread-identity", r"currentThread|ThreadLocal|\bThread\b"),
    ("monitor-lock", r"\bsynchronized\b|\bwait\(|\bnotify(All)?\(|\b\w*Lock\b|\.lock\(|"
                     r"lockInterruptibly|tryLock|\bCondition\b|\bawait\("),
    ("blocking", r"\bsleep\(|\bpark\w*\(|\.take\(|\.put\(|\.offer\(|\.poll\(|\.get\(|"
                 r"\.acquire\(|\.exchange\(|CountDownLatch|Semaphore|CyclicBarrier|Exchanger|"
                 r"BlockingQueue|waitFor|onSpinWait"),
    ("io", r"java\.io\b|java\.nio\b|\bFiles?\b|\bPaths?\b|\bSocket\w*|InputStream|"
           r"OutputStream|\b\w*Reader\b|\b\w*Writer\b|System\.(out|err|in)\b|\bURL\b|HttpClient"),
    ("jmc-concurrency", r"\bChannel\b|\bMonitors\b|\bMpProcess\b|\bNondet\b|\bJmcRuntime\b|"
                        r"\bJmcRuntimeUtils\b|\bJmcAssert\b|java\.util\.concurrent|\bAtomic\w+|"
                        r"\b(?:incrementAndGet|decrementAndGet|getAndIncrement|getAndDecrement|addAndGet|"
                        r"getAndAdd|getAndSet|compareAndSet|weakCompareAndSet\w*|compareAndExchange\w*|"
                        r"accumulateAndGet|getAndAccumulate|updateAndGet|getAndUpdate|lazySet|setRelease|"
                        r"setOpaque|setPlain)\s*\(|\.(?:increment|decrement)\(\s*\)|\.accumulate\("),
]
TOKENS = "|".join("(?P<c%d>%s)" % (i, r) for i, (_, r) in enumerate(CLASSES))
SANITY = r"readEvent|\.add\(|incrementAndGet|\+\+|\bthrow\b"
START = re.compile(r"\b(recv|tryRecv|recvNotified|recvAny|recvWhere)\s*\(|Predicate\s*<")
DECL = re.compile(r"\b(class|record|interface|enum)\s+(\w+)")
DIRS = ["agent/src", "core/src", "gradle-plugin/src", "integration-test/src", "examples"]
JDK_THROWABLES = {"Throwable", "Exception", "Error", "RuntimeException", "AssertionError",
                  "IllegalStateException", "IllegalArgumentException",
                  "UnsupportedOperationException"}
THROWABLE_METHODS = re.compile(
    r"\b(getMessage|getLocalizedMessage|toString|getCause|fillInStackTrace)\s*\([^)]*\)\s*\{")


def strip(src):
    """Blanks comments and string/char literals, keeping lengths and line breaks."""
    out = []
    i = 0
    n = len(src)
    while i < n:
        c = src[i]
        if src.startswith("//", i):
            j = src.find("\n", i)
            j = n if j < 0 else j
            out.append(" " * (j - i))
            i = j
        elif src.startswith("/*", i):
            j = src.find("*/", i + 2)
            j = n if j < 0 else j + 2
            out.append("".join(ch if ch == "\n" else " " for ch in src[i:j]))
            i = j
        elif c in "\"'":
            if src.startswith('"""', i):
                j = src.find('"""', i + 3)
                j = n if j < 0 else j + 3
            else:
                j = i + 1
                while j < n and src[j] != c:
                    j += 2 if src[j] == "\\" else 1
                j += 1
            out.append("".join(ch if ch == "\n" else " " for ch in src[i:j]))
            i = j
        else:
            out.append(c)
            i += 1
    return "".join(out)


def span_end(s, k):
    """From k, the first ';' or unmatched closing bracket at depth 0."""
    depth = 0
    i = k
    n = len(s)
    while i < n:
        c = s[i]
        if c in "([{":
            depth += 1
        elif c in ")]}":
            depth -= 1
            if depth < 0:
                return i
        elif c == ";" and depth == 0:
            return i
        i += 1
    return n


def block_end(s, b):
    """Index just after the '}' matching the '{' at b."""
    d = 0
    j = b
    while j < len(s):
        if s[j] == "{":
            d += 1
        elif s[j] == "}":
            d -= 1
            if d == 0:
                return j + 1
        j += 1
    return len(s)


def line_of(s, k):
    return s.count("\n", 0, k) + 1


def declarations(src):
    decls = []  # (file, name, kind, supers, body start, body end, record components)
    for f, (_, s) in src.items():
        for m in DECL.finditer(s):
            i = m.end()
            d = 0
            while i < len(s):
                c = s[i]
                if c in "(<":
                    d += 1
                elif c in ")>":
                    d -= 1
                elif c == "{" and d <= 0:
                    break
                elif c == ";" and d <= 0:
                    i = -1
                    break
                i += 1
            if i < 0 or i >= len(s):
                continue
            header = s[m.end():i]
            j = block_end(s, i)
            comps = ""
            if m.group(1) == "record" and "(" in header:
                comps = header[header.find("(") + 1:header.rfind(")")]
            plain = re.sub(r"\(.*\)", "", header, flags=re.S)
            plain = re.sub(r"<[^<>]*(<[^<>]*>[^<>]*)*>", "", plain)
            sup = re.search(r"\b(extends|implements)\b(.*)", plain, re.S)
            supers = set(re.findall(r"\w+", sup.group(2))) if sup else set()
            decls.append((f, m.group(2), m.group(1), supers, i, j, comps))
    return decls


def throwable_roots(decls):
    """Supertype names that end in Exception or Error and are not declared in the scanned tree
    (JDK or library exceptions): every program class extending one is a program exception."""
    declared = {x[1] for x in decls}
    return {n for x in decls for n in x[3]
            if (n.endswith("Exception") or n.endswith("Error")) and n not in declared}


PACKAGE = re.compile(r"^\s*package\s+([\w.]+)\s*;", re.M)
_packages = {}


def package_of(src, f):
    """The package a file declares (by its package line; its directory if it has none)."""
    if f not in _packages:
        m = PACKAGE.search(src[f][1])
        _packages[f] = m.group(1) if m else os.path.dirname(f)
    return _packages[f]


def visible(src, xf, yf, name):
    """Whether a type called name declared in file yf can be what file xf means by name: the same
    file or package (by the package line, so a package split over two source roots counts once),
    or an import of xf naming it (single-type, nested or on demand)."""
    if xf == yf or package_of(src, xf) == package_of(src, yf):
        return True
    ydir = os.path.dirname(yf)
    ystem = yf[:-len(".java")]
    for m in re.finditer(r"^\s*import\s+(?:static\s+)?([\w.]+?)(?:\.(\*))?\s*;", src[xf][1], re.M):
        parts = m.group(1).split(".")
        if m.group(2):
            pkg = os.sep.join(parts)
        elif parts[-1] == name:
            pkg = os.sep.join(parts[:-1])
        else:
            continue
        if ydir.endswith(os.sep + pkg) or ystem.endswith(os.sep + pkg):
            return True
    return False


def closure(decls, roots, src):
    """The types that extend or implement a root name or, transitively, a selected type that the
    declaring file can see under that name (see visible)."""
    names = set(roots)
    sel = set()
    byname = {}
    changed = True
    while changed:
        changed = False
        for idx, x in enumerate(decls):
            if idx in sel:
                continue
            if x[3] & set(roots) or any(visible(src, x[0], y[0], n)
                                        for n in x[3] for y in byname.get(n, ())):
                sel.add(idx)
                names.add(x[1])
                byname.setdefault(x[1], []).append(x)
                changed = True
    return [decls[i] for i in sorted(sel)], names


API_DIRS = tuple(os.sep + os.path.join("org", "mpi_sws", "jmc", d) + os.sep for d in ("api", "runtime"))
KEYWORDS = {"if", "for", "while", "switch", "catch", "synchronized", "return", "new", "throw",
            "super", "this", "else", "try", "do", "assert", "case"}
METHOD = re.compile(r"\b([A-Za-z_]\w*)\s*\([^;{}()]*(\([^;{}()]*\)[^;{}()]*)*\)\s*(throws[^{;]*)?\{")


def load(root, extras):
    files = []
    for top in [os.path.join(root, d) for d in DIRS] + extras:
        for dp, _, fn in os.walk(top):
            if os.sep + "build" + os.sep in dp + os.sep:
                continue
            files += [os.path.join(dp, f) for f in fn if f.endswith(".java")]
    files = sorted(set(files))
    src = {}
    for f in files:
        with open(f, encoding="utf-8", errors="replace") as fh:
            raw = fh.read()
        src[f] = (raw, strip(raw))
    return src


def tree_of(f, root, extras):
    for x in extras:
        if f.startswith(os.path.join(x, "")):
            parts = [q for q in os.path.normpath(x).split(os.sep) if q]
            if parts and parts[-1] == "java":
                parts = parts[:-1]
            if len(parts) > 1 and parts[-1] in ("context-free", "port-java"):
                return "extra:" + parts[-2] + "@" + parts[-1]
            return "extra:" + (parts[-1] if parts else x)
    r = os.path.relpath(f, root)
    for t in ("core/src/main", "core/src/test", "integration-test/src"):
        if r.startswith(t + "/"):
            return t
    return "other"


def method_index(src, decls):
    """name -> [(file, type, body start, body end)] of every method or constructor body."""
    idx = {}
    for (f, n, _, _, b, e, _) in decls:
        s = src[f][1]
        for m in METHOD.finditer(s, b + 1, e - 1):
            name = m.group(1)
            if name in KEYWORDS:
                continue
            q = m.end() - 1
            idx.setdefault(name, []).append((f, n, q, block_end(s, q)))
    # a body inside a nested type is listed under each enclosing type too; keep each body once
    for name in idx:
        seen = set()
        idx[name] = [x for x in idx[name] if not ((x[0], x[2]) in seen or seen.add((x[0], x[2])))]
    return idx


def decl_name(s, q):
    """The name of the method or constructor whose body starts at q (at or just after its '{')."""
    i = q - 1
    while i >= 0 and (s[i].isspace() or s[i] == "{"):
        i -= 1
    t = re.search(r"\bthrows\b[\w\s.,<>]*$", s[max(0, i - 300):i + 1])
    if t:
        i -= len(t.group(0))
        while i >= 0 and s[i].isspace():
            i -= 1
    if i < 0 or s[i] != ")":
        return "?"
    depth = 0
    while i >= 0:
        if s[i] == ")":
            depth += 1
        elif s[i] == "(":
            depth -= 1
            if depth == 0:
                break
        i -= 1
    m = re.search(r"([A-Za-z_]\w*)\s*$", s[max(0, i - 200):i])
    return m.group(1) if m else "?"


class Reach:
    """The project method bodies reached from a body, by the rules of the module docstring. The
    call edges of a body are computed once and kept."""

    def __init__(self, src, decls, root, extras):
        self.src = src
        self.decls = decls
        self.idx = method_index(src, decls)
        self.types = {x[1] for x in decls}
        self.supers = {}
        for x in decls:
            self.supers.setdefault(x[1], set()).update(x[3])
        self.tree = lambda f: tree_of(f, root, extras)
        self.lib = lambda f: self.tree(f) == "core/src/main"
        self.api = lambda f: self.lib(f) and any(d in f for d in API_DIRS)
        self.rel = lambda f: os.path.relpath(f, root) if f.startswith(root + os.sep) else "extra:" + f
        self.static_imports = {}
        for f, (_, s) in src.items():
            self.static_imports[f] = {m.group(2): m.group(1) for m in re.finditer(
                r"^\s*import\s+static\s+[\w.]*?\.([A-Z]\w*)\.(\w+)\s*;", s, re.M)}
        self.unfollowed = {}  # name -> {call site: set of candidate files}
        self.library = {}     # Type.method -> set of call sites
        self.cross = {}       # Type.method -> set of call sites
        self.sites = {}       # (file, body start) -> UNFOLLOWED call sites in that body
        self.edges = {}
        self.near = set()
        self.by_file = {}
        self.by_name = {}
        self.by_name_super = {}  # supertype name -> the declarations naming it
        self.named = {}
        for x in decls:
            self.by_file.setdefault(x[0], []).append(x)
            self.by_name.setdefault(x[1], []).append(x)
            for n in x[3]:
                self.by_name_super.setdefault(n, []).append(x)

    def same_program(self, f, g):
        """Whether g belongs to the program of f: the same --extra tree, or the same package of the
        same tree in the repository's trees, which hold many programs each. JMC's own code is not a
        program here."""
        t = self.tree(f)
        if self.lib(f) or t != self.tree(g):
            return False
        return t.startswith("extra:") or package_of(self.src, f) == package_of(self.src, g)

    def names(self, f, x, name):
        """Whether file f can name the type x[1] declared in x[0], a supertype of it that declares
        a method called name, or a subtype of it (same file or package, or an import), so that an
        expr.name call in f may reach x's method. A program type is never reached from another
        source tree, and not through a JMC supertype: the program holding it is another program."""
        key = (f, x[0], x[1], name)
        if key in self.named:
            return self.named[key]
        if not self.lib(x[0]) and self.tree(x[0]) != self.tree(f):
            self.named[key] = False
            return False
        declares = {y[1] for y in self.idx.get(name, [])}
        keep = (lambda z: True) if self.lib(x[0]) else (lambda z: not self.lib(z[0]))
        start = [y for y in self.by_file.get(x[0], []) if y[1] == x[1]]
        up = lambda y: [z for n in y[3] for z in self.by_name.get(n, ())
                        if keep(z) and z[1] in declares and visible(self.src, y[0], z[0], n)]
        down = lambda y: [z for z in self.by_name_super.get(y[1], ())
                          if keep(z) and visible(self.src, z[0], y[0], y[1])]
        ok = False
        for step in (up, down):
            work = list(start)
            seen = set()
            while work and not ok:
                y = work.pop()
                if (y[0], y[4]) in seen:
                    continue
                seen.add((y[0], y[4]))
                ok = visible(self.src, f, y[0], y[1])
                work += step(y)
        self.named[key] = ok
        return ok

    def sees(self, f, g, name):
        """Whether file f can mean the type name declared in g (nested types: through g's file)."""
        return f == g or self.lib(g) or visible(self.src, f, g, name) or any(
            visible(self.src, f, g, x[1]) for x in self.by_file.get(g, []))

    def name_at(self, f, q):
        return decl_name(self.src[f][1], q)

    def owner(self, f, q):
        """Names of the types whose bodies contain q in f, innermost last."""
        return [x[1] for x in self.by_file.get(f, []) if x[4] <= q < x[5]]

    def in_types(self, names, name):
        """Methods called name of the types names and of their supertypes (transitively)."""
        seen = set()
        work = list(names)
        out = []
        while work:
            t = work.pop()
            if t in seen:
                continue
            seen.add(t)
            out += [x for x in self.idx.get(name, []) if x[1] == t]
            work += list(self.supers.get(t, ()))
        return out

    def calls(self, f, a, b):
        key = (f, a)
        if key in self.edges:
            return self.edges[key]
        s = self.src[f][1]
        body = s[a:b]
        site = lambda k: "%s:%d" % (self.rel(f), line_of(s, a + k))
        found = []  # (callee, call offset in body)
        for m in re.finditer(r"\b([A-Z]\w*)\s*(?:\.|::)\s*([A-Za-z_]\w*)\s*(\(|[^\w(]|$)", body):
            t, name = m.group(1), m.group(2)
            if t in self.types:
                found += [(x, m.start()) for x in self.in_types([t], name) if self.sees(f, x[0], t)]
        for m in re.finditer(r"\bnew\s+([A-Z]\w*)\s*[(<]", body):
            found += [(x, m.start()) for x in self.idx.get(m.group(1), []) if x[1] == m.group(1)
                      and self.sees(f, x[0], x[1])]
        for m in re.finditer(r"(?<![\w.:])\b([a-z_]\w*)\s*\(", body):
            name = m.group(1)
            if name in KEYWORDS:
                continue
            hit = self.in_types(self.owner(f, a + m.start()), name)
            if not hit and name in self.static_imports.get(f, {}):
                hit = self.in_types([self.static_imports[f][name]], name)
            if not hit:
                hit = [x for x in self.idx.get(name, []) if x[0] == f]
            found += [(x, m.start()) for x in hit]
        # expr.m / expr::m: the receiver's type is not known, so every method m of the caller's own
        # program is a candidate: its package, or its whole tree for an --extra tree (one program
        # each), and the message and exception types of its tree; in JMC's code, the same file.
        # Candidates elsewhere are not followed, and each call site is listed with them.
        for m in re.finditer(r"(?:\.|::)\s*([a-z_]\w*)\s*(\(|[^\w(]|$)", body):
            name = m.group(1)
            pre = body[:m.start()].rstrip()
            q = re.search(r"\b([A-Z]\w*)$", pre)
            if q and q.group(1) in self.types:
                continue  # Type.m / Type::m, handled above
            cand = self.idx.get(name, [])
            near = [x for x in cand if x[0] == f or self.same_program(f, x[0])
                    or ((x[0], x[1]) in self.near and self.tree(x[0]) == self.tree(f))]
            found += [(x, m.start()) for x in near]
            # a candidate whose type the caller's file cannot name (no import, another package) is
            # marked "-": it can be the callee only through a supertype the file does see
            far = sorted({("+" if self.names(f, x, name) else "-") + self.rel(x[0]) for x in cand
                          if x not in near})
            if far:
                self.unfollowed.setdefault(name, {}).setdefault(site(m.start()), set()).update(far)
                self.sites.setdefault(key, set()).add(site(m.start()))
        out = []
        for (x, k) in found:
            if x[0] == f:
                out.append(x)
            elif self.lib(f):
                # library code is reached only through the JMC API files; it is followed there
                if self.api(x[0]):
                    out.append(x)
                elif self.lib(x[0]):
                    self.library.setdefault(x[1] + "." + self.name_at(x[0], x[2]), set()).add(site(k))
            elif self.lib(x[0]):
                # a program's call into JMC: followed into the API files (api/, runtime/), listed
                # otherwise
                if self.api(x[0]):
                    out.append(x)
                else:
                    self.library.setdefault(x[1] + "." + self.name_at(x[0], x[2]), set()).add(site(k))
            elif self.tree(x[0]) == self.tree(f):
                out.append(x)
            else:
                self.cross.setdefault(x[1] + "." + self.name_at(x[0], x[2]), set()).add(site(k))
        seen = set()
        out = [x for x in out if not ((x[0], x[2]) in seen or seen.add((x[0], x[2])))]
        self.edges[key] = out
        return out

    def closure(self, f, a, b):
        """[(file, type, start, end, chain)] of the bodies reached from [a, b) of f, not itself."""
        seen = {(f, a)}
        work = [(f, a, b, "")]
        out = []
        while work:
            g, x, y, chain = work.pop()
            for (h, t, q, e) in self.calls(g, x, y):
                if (h, q) in seen or (h == g and x <= q < y):
                    continue
                seen.add((h, q))
                c = chain + "->" + t + "." + decl_name(self.src[h][1], q)
                out.append((h, t, q, e, c))
                work.append((h, q, e, c))
        return out


def fixtures(src):
    out = {}
    for f, (raw, _) in src.items():
        m = re.search(r"^// GATE-FIXTURE ([\w-]+)(?: via (\w+))?\s*$", raw, re.M)
        if m:
            out[f] = (m.group(1), m.group(2))
    return out


def main():
    args = sys.argv[1:]
    root = args[0]
    extras = []
    sanity = False
    tsv = None
    utsv = None
    i = 1
    while i < len(args):
        if args[i] == "--extra":
            extras.append(os.path.abspath(args[i + 1]))
            i += 2
        elif args[i] == "--sanity":
            sanity = True
            i += 1
        elif args[i] == "--tsv":
            tsv = args[i + 1]
            i += 2
        elif args[i] == "--unfollowed-tsv":
            utsv = args[i + 1]
            i += 2
        else:
            sys.exit("unknown argument " + args[i])
    root = os.path.abspath(root)
    tok = re.compile(SANITY if sanity else TOKENS)
    src = load(root, extras)
    decls = declarations(src)
    msgs, msgnames = closure(decls, {"MpMessage"}, src)
    throwables, _ = closure(decls, JDK_THROWABLES | throwable_roots(decls), src)
    by_name = {}
    for x in decls:
        by_name.setdefault(x[1], []).append(x)
    reach = Reach(src, decls, root, extras)
    fix = fixtures(src)
    fixtype = {x[1]: x[0] for x in decls}
    rel = lambda f: (os.path.relpath(f, root) if f.startswith(root + os.sep)
                     else "extra:" + f)
    hits = []      # (section, class, origin file, hit file, line text)
    per_tree = {}  # tree -> [guard spans, message types, exception types]

    found = {}

    def scan(section, origin, f, a, b, ctx):
        raw, s = src[f]
        key = (f, a, b)
        if key not in found:
            found[key] = list(tok.finditer(s[a:b]))
        for w in found[key]:
            cls = "sanity" if sanity else CLASSES[int(w.lastgroup[1:])][0]
            ln = line_of(s, a + w.start())
            hits.append((section, cls, origin, f, (section, cls, rel(f), ln, w.group(0)),
                         "%s %s %s:%d [%s] %s  <- %s" % (
                             section, cls, rel(f), ln, w.group(0),
                             raw.splitlines()[ln - 1].strip()[:140], ctx),
                         ctx, raw.splitlines()[ln - 1].strip()))

    site_origins = {}  # UNFOLLOWED call site -> origins whose bodies hold it

    def scan_reached(section, origin, f, a, b, ctx):
        scan(section, origin, f, a, b, ctx)
        reached = reach.closure(f, a, b)
        for (h, q) in [(f, a)] + [(h, q) for (h, _, q, _, _) in reached]:
            for st in reach.sites.get((h, q), ()):
                site_origins.setdefault(st, set()).add(rel(origin) + " " + ctx)
        for (h, _, q, e, chain) in reached:
            scan(section + "-REACHED", origin, h, q, e, ctx + chain)

    bodies = []  # (file, start, end) of every scanned origin body, for section 3

    # message classes, with record-component closure
    unresolved = set()
    sel = list(msgs)
    seen = {(x[0], x[4]) for x in sel}
    work = list(sel)
    while work:
        x = work.pop()
        for t in sorted(set(re.findall(r"\b[A-Z]\w*", x[6]))):
            cand = by_name.get(t, [])
            imported = re.search(r"^\s*import\s+([\w.]+)\." + re.escape(t) + r"\s*;",
                                 src[x[0]][1], re.M)
            same = ([y for y in cand if y[0] == x[0]]
                    or [y for y in cand if package_of(src, y[0]) == package_of(src, x[0])]
                    or ([y for y in cand if imported and imported.group(1).replace(".", os.sep)
                         in os.path.dirname(y[0])]))
            if cand and not same:
                unresolved.add("%s (component of %s, %s)" % (t, x[1], rel(x[0])))
            # A component typed by an interface or a class holds any of its subtypes: they are
            # message payload too (sealed types name theirs in permits; they extend it as well).
            # At any depth: a sub-interface's implementers are subtypes of the component type too.
            subs = []
            front = list(same)
            met = {(y[0], y[4]) for y in same}
            while front:
                nxt = []
                for y in front:
                    for z in decls:
                        if (z[0], z[4]) not in met and y[1] in z[3] and visible(src, z[0], y[0], y[1]):
                            met.add((z[0], z[4]))
                            subs.append(z)
                            nxt.append(z)
                front = nxt
            for y in same + subs:
                if (y[0], y[4]) not in seen:
                    seen.add((y[0], y[4]))
                    sel.append(y)
                    work.append(y)
    reach.near = {(x[0], x[1]) for x in sel} | {(x[0], x[1]) for x in throwables}

    # 1. guard spans
    other_preds = []
    nspans = 0
    for f, (raw, s) in src.items():
        for m in START.finditer(s):
            k = m.end() if m.group(1) else m.start()
            e = span_end(s, k)
            if m.group(1) and re.match(r"\)\s*(throws\b[^{;]*)?\{", s[e:]):
                continue  # the declaration of a receive method, not a call
            if not m.group(1):
                mm = re.match(r"Predicate\s*<([^>]*)>\s*\w+\s*\([^)]*\)\s*(throws[^{]*)?\{",
                              s[m.start():])
                if mm:
                    e = block_end(s, m.start() + mm.end() - 1)
                targ = re.match(r"Predicate\s*<\s*([^>]*)>", s[m.start():])
                arg = targ.group(1).strip() if targ else "?"
                base = re.sub(r"^\?\s*(super|extends)\s+", "", arg)
                if base and base not in msgnames and base != "?":
                    other_preds.append("%s:%d Predicate<%s>" % (rel(f), line_of(s, m.start()), arg))
            nspans += 1
            per_tree.setdefault(tree_of(f, root, extras), [0, 0, 0])[0] += 1
            # A receive call's span is its argument list only: the receive method itself is not
            # part of the guard.
            scan_reached("SPAN", f, f, k, e, "span@%d" % line_of(s, m.start()))
            bodies.append((f, k, e))
    print("guards: %d spans" % nspans, file=sys.stderr)
    for p in other_preds:
        print("PREDICATE-OTHER " + p)

    # 2. message classes
    for (f, n, _, _, b, e, _) in sel:
        per_tree.setdefault(tree_of(f, root, extras), [0, 0, 0])[1] += 1
        scan_reached("MSG", f, f, b, e, n)
        bodies.append((f, b, e))
    print("message classes: %d types" % len(sel), file=sys.stderr)

    # 3. program exception classes created in a scanned body or a body it reaches
    tnames = {x[1]: x for x in throwables}
    used = {}
    for (f, a, b) in bodies:
        spans = [(f, a, b)] + [(h, q, e) for (h, _, q, e, _) in reach.closure(f, a, b)]
        for (g, x, y) in spans:
            s = src[g][1]
            for m in re.finditer(r"\bnew\s+([A-Z]\w*)\s*\(", s[x:y]):
                if m.group(1) in tnames:
                    used.setdefault(m.group(1), set()).add("%s:%d" % (rel(g), line_of(s, x + m.start())))
    for name in sorted(used):
        f, n, _, _, b, e, _ = tnames[name]
        s = src[f][1]
        ov = sorted(set(THROWABLE_METHODS.findall(s[b:e])))
        per_tree.setdefault(tree_of(f, root, extras), [0, 0, 0])[2] += 1
        print("THROWABLE %s (%s) created at %s; overrides: %s"
              % (n, rel(f), ", ".join(sorted(used[name])), ", ".join(ov) if ov else "none"))
        scan_reached("THROWABLE", f, f, b, e, n)

    # hits, fixtures, counts
    gate = [h for h in hits if h[2] not in fix and h[3] not in fix]
    fixture_hits = [h for h in hits if h[2] in fix or h[3] in fix]
    printed = {}
    for h in gate:
        if h[4] not in printed:
            printed[h[4]] = [h[5], 0]
        printed[h[4]][1] += 1
    for k in sorted(printed, key=lambda k: (k[2], k[3], k[0], k[4])):
        line, n = printed[k]
        print(line + ("  (+%d more origins)" % (n - 1) if n > 1 else ""))
    if tsv:
        rows = {}
        for h in gate:
            k = (h[4][2], h[4][3])
            r = rows.setdefault(k, {"cls": set(), "tok": set(), "sec": set(), "chain": None,
                                    "origins": set(), "trees": set(), "src": h[7]})
            c = rel(h[2]) + " " + h[6]
            if r["chain"] is None or c.count("->") < r["chain"].count("->"):
                r["chain"] = c
            r["cls"].add(h[1])
            r["tok"].add(h[4][4])
            r["sec"].add(h[0])
            r["origins"].add(rel(h[2]) + " " + h[6].split("->")[0])
            r["trees"].add(tree_of(h[2], root, extras))
        with open(tsv, "w", encoding="utf-8") as out:
            out.write("file:line\tclasses\ttokens\tsections\tshortest chain (origin file, origin, bodies)"
                      "\torigins\tprograms\tsource\tall origins\n")
            for k in sorted(rows):
                r = rows[k]
                out.write("%s:%d\t%s\t%s\t%s\t%s\t%d\t%d\t%s\t%s\n" % (
                    k[0], k[1], ",".join(sorted(r["cls"])), " ".join(sorted(r["tok"])),
                    ",".join(sorted(r["sec"])), r["chain"], len(r["origins"]), len(r["trees"]),
                    r["src"].replace("\t", " ")[:160], " | ".join(sorted(r["origins"]))))
    seen_fix = set()
    for h in fixture_hits:
        if h[4] not in seen_fix:
            seen_fix.add(h[4])
            print("FIXTURE-HIT " + h[5])
    for k in sorted(reach.library):
        print("LIBRARY %s (JMC code outside api/ and runtime/, not followed) at %s"
              % (k, " ".join(sorted(reach.library[k]))))
    for k in sorted(reach.cross):
        print("CROSS-TREE %s (declared in another source tree, not followed) at %s"
              % (k, " ".join(sorted(reach.cross[k]))))
    for u in sorted(unresolved):
        print("UNRESOLVED-COMPONENT " + u)
    for name in sorted(reach.unfollowed):
        for st in sorted(reach.unfollowed[name]):
            c = sorted(reach.unfollowed[name][st])
            np = sum(1 for x in c if x.startswith("+"))
            shown = [x for x in c if x.startswith("+")] + [x for x in c if x.startswith("-")][:max(0, 3 - np)]
            print("UNFOLLOWED %s at %s (%d candidates not followed, %d of a type the caller can name"
                  " (+): %s%s)" % (name, st, len(c), np, " ".join(shown),
                                   " and %d more" % (len(c) - len(shown)) if len(c) > len(shown) else ""))
    if utsv:
        with open(utsv, "w", encoding="utf-8") as out:
            out.write("site\tname\tcandidates\tof a nameable type\tcandidate files\torigins\tall origins\n")
            for name in sorted(reach.unfollowed):
                for st in sorted(reach.unfollowed[name]):
                    c = sorted(reach.unfollowed[name][st])
                    o = sorted(site_origins.get(st, ()))
                    out.write("%s\t%s\t%d\t%d\t%s\t%d\t%s\n" % (
                        st, name, len(c), sum(1 for x in c if x.startswith("+")), " ".join(c), len(o),
                        " | ".join(o)))
    missed = 0
    for f in sorted(fix):
        cls, via = fix[f]
        want = fixtype.get(via) if via else f
        ok = any(h[2] == f and h[1] == cls and h[3] == want for h in fixture_hits)
        print("FIXTURE %s %s%s %s" % ("ok" if ok else "MISSED", cls, " via " + via if via else "",
                                      rel(f)))
        missed += 0 if ok else 1
    for t in sorted(per_tree):
        g, m, x = per_tree[t]
        print("TREE %s guard-spans=%d message-types=%d exception-types=%d" % (t, g, m, x))
    print("hits: %d gate lines (%d by class: %s), %d fixture hits, %d fixtures missed"
          % (len(printed), len(gate), ", ".join("%s %d" % (c, sum(1 for h in gate if h[1] == c))
                                                 for c, _ in CLASSES), len(fixture_hits), missed),
          file=sys.stderr)
    # With --sanity the fixtures' tokens are not searched, so their check does not apply.
    sys.exit(1 if missed and not sanity else 0)


if __name__ == "__main__":
    main()
