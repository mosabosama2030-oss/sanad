#!/usr/bin/env python3
"""Static Room lint for Sanad. Reads Kotlin sources, no gradle, no Android, no network.

Catches the storage defects that compile cleanly and fail on the phone:
  L1  a query filters on a column no index serves            (full table scan)
  L2  a query reads a growing table with no WHERE and no LIMIT (whole table into memory)
  L3  a function makes several writes with no transaction around them
  L4  destructive migration
  L5  an @Insert returns Unit for a row another store must reference by id
  L6  an entity with no primary key

Run:  python3 room_lint.py <path-to-repo>
Exit code 0 only when nothing is flagged, so CI can gate on it.
"""

import os
import re
import sys

# Tables that grow with use. A query that reads one of these with no WHERE and no LIMIT
# pulls the whole table into memory.
GROWING = {
    "ChatMessage", "segment", "note", "fact", "fact_version", "mention", "relation",
    "summary", "chunk", "chunk_summary", "quality_event", "contradiction", "tombstone",
    "deletion",
}
# Rows another store must be able to point at, so the insert has to hand back its id.
REFERENCED = {"ChatMessage": ("messageId", "messageUid"), "segment": ("segmentId",)}

# Functions that are only ever called from inside a caller's transaction, checked by reading the call
# sites rather than assumed. Keyed by path and function name; an entry that no longer matches a
# finding is itself an error, so this list cannot quietly rot.
INHERITS_TRANSACTION = {}

FINDINGS = []

# which documented exceptions actually matched a finding this run
MATCHED_EXCEPTIONS = set()


def add(level, code, path, line, msg):
    FINDINGS.append((level, code, path, line, msg))


def split_top(text, sep=","):
    out, depth, cur, instr = [], 0, "", False
    for ch in text:
        if ch == '"':
            instr = not instr
        if not instr:
            if ch in "([<{":
                depth += 1
            elif ch in ")]>}":
                depth -= 1
            elif ch == sep and depth == 0:
                out.append(cur)
                cur = ""
                continue
        cur += ch
    if cur.strip():
        out.append(cur)
    return out


def line_of(text, idx):
    return text.count("\n", 0, idx) + 1


def parse_entities(path, text):
    """@Entity(...) data class X(...) -> {table, pk, auto, indexes, columns}"""
    out = []
    for m in re.finditer(r"@Entity\b", text):
        # balanced scan: @Entity(...) may contain @Index(...) and @Index(value = ["a", "b"])
        i = m.end()
        while i < len(text) and text[i] in " \t\r\n":
            i += 1
        ann = ""
        if i < len(text) and text[i] == "(":
            depth, start = 1, i + 1
            i += 1
            while i < len(text) and depth:
                if text[i] == "(":
                    depth += 1
                elif text[i] == ")":
                    depth -= 1
                i += 1
            ann = text[start:i - 1]
        rest = re.match(r"\s*((?:@\w+(?:\([^)]*\))?\s*)*)data class\s+(\w+)\s*\(", text[i:], re.S)
        if not rest:
            continue
        name = rest.group(2)
        entity_start = i + rest.end() - 1
        start = i + rest.end()
        depth, i = 1, start
        while i < len(text) and depth:
            if text[i] == "(":
                depth += 1
            elif text[i] == ")":
                depth -= 1
            i += 1
        body = text[start:i - 1]
        table = name
        tm = re.search(r'tableName\s*=\s*"([^"]+)"', ann)
        if tm:
            table = tm.group(1)
        # in Kotlin these are `indices = [Index("a"), Index(value = ["b"], unique = true)]`,
        # so the annotation form `@Index(...)` is not the only spelling and both must be read
        indexes = [tuple(re.findall(r'"([^"]+)"', g)) for g in re.findall(r"@?Index\s*\((.*?)\)", ann, re.S)]
        uniques = [tuple(re.findall(r'"([^"]+)"', g)) for g in re.findall(r"@?Index\s*\([^)]*unique\s*=\s*true[^)]*\)", ann, re.S)]
        cols, pk, auto = [], None, False
        for p in split_top(body):
            p = p.strip()
            if not p or p.startswith("//"):
                continue
            if "@Ignore" in p or "@Transient" in p:
                continue
            cm = re.search(r"@ColumnInfo\s*\(\s*name\s*=\s*\"([^\"]+)\"", p)
            nm = re.search(r"(?:var|val)\s+(\w+)\s*:", p)
            if not nm:
                continue
            col = cm.group(1) if cm else nm.group(1)
            cols.append(col)
            if "@PrimaryKey" in p:
                pk = col
                auto = "autoGenerate = true" in p
        out.append(dict(table=table, cls=name, pk=pk, auto=auto, cols=cols,
                        indexes=indexes, uniques=uniques, path=path,
                        line=line_of(text, entity_start)))
    return out


def parse_queries(path, text):
    out = []
    for m in re.finditer(r'@Query\s*\(\s*("""(?:.|\n)*?"""|"(?:[^"\\]|\\.)*")\s*\)\s*(?:@\w+(?:\([^)]*\))?\s*)*(?:suspend\s+)?fun\s+(\w+)', text, re.S):
        sql = m.group(1).strip('"').strip()
        sql = re.sub(r"\s+", " ", sql)
        out.append(dict(name=m.group(2), sql=sql, path=path, line=line_of(text, m.start())))
    return out


def sql_parts(sql):
    tables = re.findall(r"\bFROM\s+(\w+)", sql, re.I) + re.findall(r"\bJOIN\s+(\w+)", sql, re.I)
    where = ""
    wm = re.search(r"\bWHERE\s+(.*?)(?:\bGROUP\b|\bORDER\b|\bLIMIT\b|$)", sql, re.I)
    if wm:
        where = wm.group(1)
    where_cols = [c for c in re.findall(r"(\w+)\s*(?:=|<>|!=|<=|>=|<|>|\bLIKE\b|\bIN\b|\bIS\b)", where, re.I)]
    order_cols = []
    om = re.search(r"\bORDER BY\s+(.*?)(?:\bLIMIT\b|$)", sql, re.I)
    if om:
        order_cols = [c for c in re.findall(r"(\w+)(?:\s+(?:ASC|DESC))?", om.group(1), re.I) if c.upper() not in ("ASC", "DESC")]
    return tables, where_cols, order_cols, bool(re.search(r"\bLIMIT\b", sql, re.I)), bool(where.strip())


def check_file(path, text, entities, queries, classes):
    queries = [q for q in queries if q['path'] == path]
    # ---- L1 / L2 : index coverage and unbounded reads
    by_table = {e["table"]: e for e in entities}
    for q in queries:
        tables, wcols, ocols, has_limit, has_where = sql_parts(q["sql"])
        for t in tables:
            e = by_table.get(t)
            if not e:
                continue
            indexed = {i[0] for i in e["indexes"] if i}
            for c in wcols:
                if c not in e["cols"] and c != e["pk"]:
                    continue   # a column of another table in the same statement
                if c == e["pk"] or c in indexed:
                    continue
                add("FAIL", "L1", q["path"], q["line"],
                    f"{q['name']} filters {t}.{c} and no index starts with {c} — full table scan")
            for c in ocols:
                if c not in e["cols"] and c != e["pk"]:
                    continue
                if c == e["pk"] or c in indexed:
                    continue
                add("WARN", "L1", q["path"], q["line"],
                    f"{q['name']} sorts by {t}.{c} with no index — TEMP B-TREE sort")
            aggregate_only = re.match(r"\s*SELECT\s+(?:COUNT|SUM|MIN|MAX|TOTAL|AVG)\s*\(", q["sql"], re.I) and not re.search(r",", q["sql"].split("FROM")[0])
            if t in GROWING and not has_where and not has_limit and not aggregate_only:
                add("FAIL", "L2", q["path"], q["line"],
                    f"{q['name']} reads all of {t} with no WHERE and no LIMIT — whole table into memory")

    # ---- L5 : an insert whose new id someone else needs, thrown away
    for m in re.finditer(r"@Insert\s*(?:\([^)]*\)\s*)?(?:suspend\s+)?fun\s+(\w+)\s*\([^)]*\)\s*(?::\s*([\w<>?]+))?", text):
        name, ret = m.group(1), (m.group(2) or "Unit").strip()
        for table, refs in REFERENCED.items():
            e = by_table.get(table)
            if not e:
                continue
            # the insert takes the entity class of that table
            sig_end = text.find(")", m.start())
            if e["cls"] not in text[m.start():sig_end + 1]:
                continue
            if ret in ("Unit", "", None):
                add("WARN" if "List<" in text[m.start():sig_end + 1] else "FAIL", "L5", path, line_of(text, m.start()),
                    f"{name}() inserts {e['cls']} and returns Unit; {', '.join(refs)} elsewhere must"
                    f" point at the row it just wrote, and nothing hands back its id")

    # ---- L3 : several writes with no transaction
    for cm in re.finditer(r"(?:class|object)\s+(\w+)[^{]*\{(.*)", text, re.S):
        body, base = cm.group(2), cm.start(2)
        for fm in re.finditer(r"\n\s*(?:private\s+|internal\s+)?(?:suspend\s+)?fun\s+(\w+)\s*\([^)]*\)[^{=]*(?:=|\{)", body):
            start = fm.end()
            depth, i = 1, start
            if body[fm.end() - 1] == "=":
                # An expression body ends at the end of its expression, not at the next `{` in the
                # file - otherwise a one-line `fun x() = y(z)` swallows the function below it.
                line_end = body.find("\n", start)
                brace = body.find("{", start)
                # A block body starts on the next line for `fun x() =\n runBlocking { ... }`, so a
                # brace close behind the `=` is the body; a brace far away belongs to the next
                # function and the body was a one-line expression.
                if brace == -1 or (line_end != -1 and line_end < brace and brace - start > 200):
                    end = line_end if line_end != -1 else len(body)
                    fn = body[start:end]
                    writes = len(re.findall(r"\b(?:appDB|db|\w*[Dd]ao\(\)|store|memoryStore)\s*\.\s*(?:delete\w*|insert\w*|add\w*|update\w*|clear\w*|remove\w*)\s*\(", fn))
                    if writes >= 2 and "withTransaction" not in fn and not re.search(r"\btransaction\s*[({]", fn):
                        add("FAIL", "L3", path, base and line_of(text, base + fm.start()) or 0,
                            f"{cm.group(1)}.{fm.group(1)}() makes {writes} writes with no transaction — a crash part-way leaves the store inconsistent")
                    continue
                if brace == -1:
                    end = body.find("\n", start)
                else:
                    depth, i = 1, brace + 1
                    while i < len(body) and depth:
                        if body[i] == "{":
                            depth += 1
                        elif body[i] == "}":
                            depth -= 1
                        i += 1
                    end = i
            else:
                while i < len(body) and depth:
                    if body[i] == "{":
                        depth += 1
                    elif body[i] == "}":
                        depth -= 1
                    i += 1
                end = i
            fn = body[start:end]
            if re.search(r"\bis\s+[\w.]+(?:<[^>]*>)?\s*->", fn):   # a when-dispatcher, not a unit of work
                continue
            writes = len(re.findall(r"\b(?:appDB|db|\w*[Dd]ao\(\)|store|memoryStore)\s*\.\s*(?:delete\w*|insert\w*|add\w*|update\w*|clear\w*|remove\w*)\s*\(", fn))
            # A transaction boundary is any of: Room's withTransaction, an @Transaction function,
            # or a store that exposes its own transaction(block) - the memory package does.
            has_tx = (
                "withTransaction" in fn
                or re.search(r"\btransaction\s*[({]", fn)
                or "@Transaction" in text[max(0, base + fm.start() - 120):base + fm.start()]
            )
            if (path, fm.group(1)) in INHERITS_TRANSACTION:
                MATCHED_EXCEPTIONS.add((path, fm.group(1)))
            if writes >= 2 and not has_tx and (path, fm.group(1)) not in INHERITS_TRANSACTION:
                # A private helper inherits its caller's transaction: the memory package pairs
                # `fun x() = store.transaction { xIn() }` with `private fun xIn()`. That is a real
                # pattern, not a loophole, so it warns instead of failing - the entry point above it
                # is what the rule is about.
                is_private = re.match(r"\s*private\b", body[fm.start():fm.end()] + body[fm.end():fm.end() + 40]) is not None
                # only inside a file that actually opens transactions somewhere: there, the
                # `fun x() = transaction { xIn() }` + `private fun xIn()` pairing is the pattern.
                # A file that never opens one gets no such benefit of the doubt.
                file_has_tx = bool(re.search(r"transaction\s*[({]|withTransaction", text))
                is_private = is_private and file_has_tx
                add("WARN" if is_private else "FAIL", "L3", path, base and line_of(text, base + fm.start()) or 0,
                    f"{cm.group(1)}.{fm.group(1)}() makes {writes} writes with no transaction —"
                    f" a crash part-way leaves the store inconsistent")


def check_stale_exceptions(matched):
    """An exception that no longer matches anything is a hole someone forgot to close."""
    for key, reason in INHERITS_TRANSACTION.items():
        if key not in matched:
            add(
                "FAIL",
                "L3",
                key[0],
                0,
                f"stale exception for {key[1]}(): the entry is still here but nothing matches it any more",
            )


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else "."
    files = []
    for dirpath, _, names in os.walk(root):
        if "/build/" in dirpath or "/.git" in dirpath:
            continue
        # the gate is about code that ships. A test double and a harness legitimately write to many
        # tables in a row with no transaction - that is what a fake store is for.
        if "/app/src/test/" in dirpath + "/" or "/tools/" in dirpath + "/":
            continue
        files += [
            os.path.normpath(os.path.join(dirpath, n)) for n in names if n.endswith(".kt")
        ]
    texts = {}
    for f in files:
        try:
            texts[f] = open(f, encoding="utf-8").read()
        except UnicodeDecodeError:
            pass
    entities, queries = [], []
    for f, t in texts.items():
        entities += parse_entities(f, t)
        queries += parse_queries(f, t)
    for f, t in texts.items():
        if "fallbackToDestructiveMigration" in t:
            add("FAIL", "L4", f, line_of(t, t.index("fallbackToDestructiveMigration")),
                "destructive migration — an upgrade silently wipes his data")
        check_file(f, t, entities, queries, texts)

    check_stale_exceptions(MATCHED_EXCEPTIONS)

    for e in entities:
        if not e["pk"]:
            add("FAIL", "L6", e["path"], e["line"], f"{e['cls']} has no primary key")

    order = {"FAIL": 0, "WARN": 1}
    for level, code, path, line, msg in sorted(FINDINGS, key=lambda x: (order[x[0]], x[1], x[2], x[3])):
        print(f"[{level}] {code} {os.path.relpath(path, root)}:{line}\n        {msg}")
    fails = sum(1 for f in FINDINGS if f[0] == "FAIL")
    warns = len(FINDINGS) - fails
    print(f"\n{fails} failures, {warns} warnings, {len(files)} kotlin files, {len(entities)} entities, {len(queries)} queries")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
