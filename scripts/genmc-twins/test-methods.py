#!/usr/bin/env python3
"""List every test method of the core and integration-test modules.

Usage:
  test-methods.py <repo-root>            one tab-separated row per method:
      module  Class.method  disabled  file:line
  test-methods.py --jobs <repo-root>     jobs file for baseline-run.sh, one row per method that is
      not @Disabled: "<module>\t<Class.method>\t1"

Source sets: core/src/test/java and integration-test/src/test/java, every .java file. Methods:
those annotated with @Test or @JmcCheck, after blanking comments and string literals. The class
of a method is the innermost class declaration around it (a static nested class is written
Outer$Inner, the name JUnit and Gradle use); the package is read from the file. A method is
"disabled" when it or its class carries @Disabled. The rows are sorted by module and name.
"""
import os
import re
import sys

MODULES = ["core", "integration-test"]
ANNOT = re.compile(r"@(Test|JmcCheck)\b(?!\w)")
METHOD = re.compile(r"\b(?:public\s+|protected\s+|private\s+|static\s+|final\s+)*"
                    r"(?:<[^>]*>\s*)?[\w<>\[\], ?.]+\s+(\w+)\s*\(")
CLASS = re.compile(r"\b(class|interface|enum|record)\s+(\w+)")


def blank(src):
    out = []
    i, n = 0, len(src)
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


def classes(s):
    """(name, body start, body end, disabled) of every class declaration."""
    out = []
    for m in CLASS.finditer(s):
        i = m.end()
        while i < len(s) and s[i] not in "{;":
            i += 1
        if i >= len(s) or s[i] != "{":
            continue
        d = 0
        j = i
        while j < len(s):
            if s[j] == "{":
                d += 1
            elif s[j] == "}":
                d -= 1
                if d == 0:
                    break
            j += 1
        head = s[max(0, m.start() - 300):m.start()]
        last = max(head.rfind("}"), head.rfind(";"), head.rfind("{"))
        disabled = "@Disabled" in head[last + 1:]
        out.append((m.group(2), i, j, disabled))
    return out


def methods(root):
    rows = []
    for mod in MODULES:
        base = os.path.join(root, mod, "src", "test", "java")
        for dp, _, fn in os.walk(base):
            for f in fn:
                if not f.endswith(".java"):
                    continue
                path = os.path.join(dp, f)
                with open(path, encoding="utf-8", errors="replace") as fh:
                    s = blank(fh.read())
                pk = re.search(r"^\s*package\s+([\w.]+)\s*;", s, re.M)
                pkg = pk.group(1) + "." if pk else ""
                cls = classes(s)
                for a in ANNOT.finditer(s):
                    m = METHOD.search(s, a.end())
                    if not m:
                        continue
                    pos = a.start()
                    chain = [c for c in cls if c[1] < pos < c[2]]
                    if not chain:
                        continue
                    chain.sort(key=lambda c: c[1])
                    name = "$".join(c[0] for c in chain)
                    between = s[a.end():m.start()]
                    pre = s[max(0, a.start() - 300):a.start()]
                    last = max(pre.rfind("}"), pre.rfind(";"), pre.rfind("{"))
                    disabled = ("@Disabled" in pre[last + 1:] or "@Disabled" in between
                                or any(c[3] for c in chain))
                    line = s.count("\n", 0, a.start()) + 1
                    rows.append((mod, pkg + name + "." + m.group(1), disabled,
                                 "%s:%d" % (os.path.relpath(path, root), line)))
    seen = set()
    out = []
    for r in sorted(rows):
        if (r[0], r[1]) in seen:
            continue
        seen.add((r[0], r[1]))
        out.append(r)
    return out


def main():
    args = sys.argv[1:]
    jobs = "--jobs" in args
    root = [a for a in args if a != "--jobs"][0]
    for mod, sel, disabled, where in methods(root):
        if jobs:
            if not disabled:
                print("%s\t%s\t1" % (mod, sel))
        else:
            print("%s\t%s\t%s\t%s" % (mod, sel, "disabled" if disabled else "-", where))


if __name__ == "__main__":
    main()
