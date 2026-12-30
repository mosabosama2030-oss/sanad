#!/usr/bin/env python3
"""Checks every `// tx-inherited:` claim in the tree, because a comment is not a transaction.

    python3 tx_inherited_audit.py <repo>

A function that makes several writes says so above its signature, naming the caller that holds the
transaction. room_lint.py trusts that sentence. This checks it:

  X1  the opener the comment names exists in the tree
  X2  the opener opens a transaction, or is itself a verified tx-inherited function (chain followed,
      with a cycle guard)
  X3  the marked function is actually called from inside the opener's body

Any of the three failing means the marker is a claim, not a fact, and the function is an untransacted
multi-write that the lint has been told to ignore. Exit 0 only when every claim verifies.
"""

import os
import re
import sys

FUN = re.compile(
    r"(?P<indent>^[ \t]*)(?P<mods>(?:private |internal |public |protected |override |suspend |inline )*)"
    r"fun\s+(?P<name>\w+)\s*\([^)]*\)[^{=]*(?P<tail>=|\{)",
    re.M,
)
TX = re.compile(r"\b(?:withTransaction|runInTransaction|beginTransaction|transaction)\s*[({]")
MARKER = re.compile(r"//\s*tx-inherited:\s*([A-Za-z_]\w*)")


def body_at(text, start):
    """Text of the function body starting at `start`, where the body opens with { or =."""
    i = start
    if text[i] == "=":
        brace = text.find("{", i)
        if brace == -1:
            return text[i:text.find("\n", i)]
        # keep the expression before the block: `= store.transaction { ... }` is a transaction,
        # and it lives outside the braces.
        depth, j, head = 0, brace, text[i:brace]
        while j < len(text):
            if text[j] == "{":
                depth += 1
            elif text[j] == "}":
                depth -= 1
                if depth == 0:
                    return head + text[brace:j + 1]
            j += 1
        return head
    depth, j = 0, i
    while j < len(text):
        if text[j] == "{":
            depth += 1
        elif text[j] == "}":
            depth -= 1
            if depth == 0:
                return text[i:j + 1]
        j += 1
    return text[i:]


def line_of(text, idx):
    return text.count("\n", 0, idx) + 1


def load(root):
    files = []
    for dirpath, _, names in os.walk(root):
        if "/build/" in dirpath or "/.git" in dirpath:
            continue
        if "/src/test/" in dirpath or "/src/androidTest/" in dirpath:
            continue
        files += [os.path.join(dirpath, n) for n in names if n.endswith(".kt")]
    return {f: open(f, encoding="utf-8").read() for f in files}


def functions(text):
    out = {}
    for m in FUN.finditer(text):
        out.setdefault(m.group("name"), []).append(
            dict(name=m.group("name"), start=m.start(), body=body_at(text, m.end() - 1),
                 private="private" in m.group("mods"), line=line_of(text, m.start())))
    return out


def reachable_call(opener, target, funcs, depth=3):
    """True when `target` is called from the opener's body, or from the body of a function the
    opener calls (up to `depth`), because the opener's transaction wraps all of it."""
    seen, frontier = set(), [opener]
    for _ in range(depth + 1):
        nxt = []
        for fn in frontier:
            if re.search(r"\b" + re.escape(target) + r"\s*\(", fn["body"]):
                return True
            for name in set(re.findall(r"\b([A-Za-z_]\w*)\s*\(", fn["body"])):
                if name in seen:
                    continue
                seen.add(name)
                nxt += funcs.get(name, [])
        frontier = nxt
    return False


def main(root):
    sources = load(root)
    funcs = {}
    for path, text in sources.items():
        for name, defs in functions(text).items():
            for d in defs:
                d["path"] = path
                funcs.setdefault(name, []).append(d)

    def opens_tx(fn, seen=()):
        if TX.search(fn["body"]):
            return True, f"{fn['name']} opens one itself"
        if fn["name"] in seen:
            return False, "cycle"
        marker = MARKER.search(sources[fn["path"]][max(0, fn["start"] - 400):fn["start"]])
        if marker and marker.group(1) in funcs:
            for up in funcs[marker.group(1)]:
                ok, why = opens_tx(up, seen + (fn["name"],))
                if ok:
                    return True, f"through {up['name']}: {why}"
        return False, "no transaction in the opener or its chain"

    findings, checked = [], 0
    for path, text in sources.items():
        for m in MARKER.finditer(text):
            checked += 1
            opener_name = m.group(1)
            after = text[m.end():m.end() + 700]
            fm = FUN.search(after)
            marked = fm.group("name") if fm else "?"
            where = f"{os.path.relpath(path, root)}:{line_of(text, m.start())}"
            openers = funcs.get(opener_name)
            if not openers:
                findings.append((where, marked, f"X1 names {opener_name}(), which is not in the tree"))
                continue
            ok, why = False, ""
            for op in openers:
                ok, why = opens_tx(op)
                if ok:
                    called = reachable_call(op, marked, funcs, depth=3)
                    if not called:
                        findings.append((where, marked,
                                         f"X3 {marked}() is not called from {opener_name}()"
                                         f" ({os.path.basename(op['path'])}:{op['line']}), so it never"
                                         f" runs inside that transaction"))
                        ok = False
                    break
            if not ok:
                if not any(TX.search(op["body"]) or MARKER.search(
                        sources[op["path"]][max(0, op["start"] - 400):op["start"]]) for op in openers):
                    findings.append((where, marked, f"X2 {opener_name}() does not open a transaction"))

    for where, marked, msg in findings:
        print(f"[FAIL] {where}  {marked}()\n        {msg}")
    print(f"\n{checked} tx-inherited claims, {len(findings)} that do not verify")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1] if len(sys.argv) > 1 else "."))
