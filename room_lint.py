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
      python3 room_lint.py <path-to-repo> --baseline room_lint_baseline.txt
      python3 room_lint.py <path-to-repo> --write-baseline room_lint_baseline.txt

Exit code 0 only when nothing new is flagged, so CI can gate on it without a backlog
blocking the build. Findings already in the baseline are printed as KNOWN and do not fail;
a finding not in it is printed as NEW and does. Delete a line from the baseline when the
defect is fixed, and the check starts guarding it again.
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

FINDINGS = []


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


def nearest_marker(text, at, pattern):
    """The marker that belongs to the declaration at `at`: the nearest one above it, and only if
    nothing else was declared in between. A fixed-width window is not enough -- in a dense DAO
    sixteen wipes sit sixty characters apart, and a window wide enough to reach one always
    reaches three."""
    if at is None:
        return None
    region_start = max(text.rfind("@Query", 0, at), text.rfind("@Entity", 0, at),
                       text.rfind("\n\n", 0, at))
    region = text[max(0, region_start):at]
    hits = re.findall(pattern, region)
    return re.match(pattern, hits[-1]) if hits else None


def line_of(text, idx):
    return text.count("\n", 0, idx) + 1


def parse_entities(path, text):
    """@Entity(...) data class X(...) -> {table, pk, auto, indexes, columns}"""
    out = []
    for m in re.finditer(r"@Entity\s*(?:\((.*?)\))?\s*((?:@\w+(?:\([^)]*\))?\s*)*)data class\s+(\w+)\s*\(", text, re.S):
        ann, _, name = m.group(1) or "", m.group(2) or "", m.group(3)
        start = m.end()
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
        # Kotlin writes these as Index("col") / Index(value = ["col"], unique = true) inside
        # indices = [...], with no leading @, so the @ must be optional or no index is ever seen.
        indexes = [tuple(re.findall(r'"([^"]+)"', g)) for g in re.findall(r"@?\bIndex\s*\((.*?)\)", ann, re.S)]
        uniques = [tuple(re.findall(r'"([^"]+)"', g)) for g in re.findall(r"@?\bIndex\s*\([^)]*unique\s*=\s*true[^)]*\)", ann, re.S)]
        # A composite key is written the same way the indexes are: primaryKeys = ["a", "b"] inside
        # @Entity, with no @PrimaryKey annotation anywhere. Read it, or a table keyed that way
        # reads as having no key at all.
        comp = re.search(r"primaryKeys\s*=\s*\[(.*?)\]", ann, re.S)
        pk_cols = re.findall(r'"([^"]+)"', comp.group(1)) if comp else []
        cols, auto = [], False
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
                pk_cols = [col]
                auto = "autoGenerate = true" in p
        # A table whose size is bounded by construction can say so, and then its unbounded reads
        # are allowed. The declaration is printed with every run so it stays visible: a silence
        # nobody can see is how a check stops guarding anything.
        bounded = nearest_marker(text, m.start(), r"//\s*lint:\s*bounded\b[^\n]*")
        out.append(dict(table=table, cls=name, pk=pk_cols, auto=auto, cols=cols,
                        indexes=indexes, uniques=uniques, path=path,
                        line=line_of(text, m.start()),
                        bounded=bounded.group(0).strip() if bounded else None))
    return out


def parse_queries(path, text):
    out = []
    for m in re.finditer(r'@Query\s*\(\s*("""(?:.|\n)*?"""|"(?:[^"\\]|\\.)*")\s*\)\s*(?:@\w+(?:\([^)]*\))?\s*)*(?:suspend\s+)?fun\s+(\w+)', text, re.S):
        sql = m.group(1).strip('"').strip()
        sql = re.sub(r"\s+", " ", sql)
        out.append(dict(name=m.group(2), sql=sql, path=path, line=line_of(text, m.start()), at=m.start()))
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

        # L7: `DELETE FROM t` with no WHERE is a wipe. It reads no rows, so it is not L2's
        # business — but a missing WHERE is also how a mistake becomes data loss rather than a
        # slow query, so it gets its own rule. Declared (`// lint: wipe <what>`), it is deliberate
        # and printed; undeclared, it warns.
        if re.match(r"\s*DELETE\s+FROM\b", q["sql"], re.I) and not has_where:
            at = q.get("at")
            declared = nearest_marker(text, at, r"//\s*lint:\s*wipe\b[^\n]*")
            if declared:
                add("INFO", "L7", q["path"], q["line"],
                    f"{q['name']} deletes every row of {tables[0] if tables else '?'},"
                    f" declared: {declared.group(0).strip()}")
            else:
                add("WARN", "L7", q["path"], q["line"],
                    f"{q['name']} deletes every row of {tables[0] if tables else '?'} with no WHERE —"
                    f" if that is the wipe, declare it with // lint: wipe <what it wipes>;"
                    f" if it is not, it is data loss")

        for t in tables:
            e = by_table.get(t)
            if not e:
                continue
            # A composite PRIMARY KEY is a real SQLite index, and it serves a query that constrains
            # a prefix of its columns (k1, or k1+k2, ...), which is what EXPLAIN QUERY PLAN shows:
            # `level=? AND period=?` uses the autoindex, `period=?` alone scans. So the key covers
            # its leading run of constrained columns and nothing beyond it.
            pk = e["pk"]
            key_covered = set()
            for i in range(1, len(pk) + 1):
                if all(pk[j] in wcols for j in range(i)):
                    key_covered |= set(pk[:i])
                else:
                    break
            by_index = {i[0] for i in e["indexes"] if i}
            indexed = by_index | key_covered                 # filters: a constrained key prefix
            ordered = by_index | set(pk[:1])                 # sorting: the leading key column
            for c in wcols:
                if c not in e["cols"]:
                    continue          # belongs to another table in the same statement (a subquery)
                if c in indexed:
                    continue
                add("FAIL", "L1", q["path"], q["line"],
                    f"{q['name']} filters {t}.{c} and no index starts with {c} — full table scan")
            # A sort is served when some index has the WHERE's columns as its prefix and then the
            # ORDER BY columns in order: `WHERE docId=? ORDER BY ordinal` uses (docId, ordinal).
            order_seq = [c for c in ocols if c in e["cols"]]
            if order_seq:
                candidates = [list(i) for i in e["indexes"] if i] + ([pk] if pk else [])
                covered = False
                for idx in candidates:
                    if idx and idx[0] == order_seq[0]:
                        covered = True        # a range on the sort column still comes back in order
                        break
                    rest = list(idx)
                    while rest and rest[0] in wcols:
                        rest.pop(0)
                    if len(rest) >= len(order_seq) and rest[:len(order_seq)] == order_seq:
                        covered = True
                        break
                if not covered:
                    add("WARN", "L1", q["path"], q["line"],
                        f"{q['name']} sorts by {t}.{', '.join(order_seq)} with no index that leads"
                        f" there — TEMP B-TREE sort")
            # COUNT/SUM/MAX return one row; nothing is pulled into memory.
            aggregate_only = bool(re.match(r"\s*SELECT\s+(?:DISTINCT\s+)?(?:COUNT|SUM|AVG|MIN|MAX)\s*\(",
                                           q["sql"], re.I))
            reads_rows = bool(re.match(r"\s*(?:SELECT|WITH)\b", q["sql"], re.I))
            if reads_rows and t in GROWING and not has_where and not has_limit \
                    and not aggregate_only and not e.get("bounded"):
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
                brace = body.find("{", start)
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
            # A helper the caller runs inside its own transaction says so above the signature
            # ("// tx-inherited: captureIn opens the transaction and calls this"). The lint reads
            # one function at a time and cannot see the caller's block; the marker is how the
            # author states it, and an unmarked helper still fails.
            if "tx-inherited" in text[max(0, base + fm.start() - 300):base + fm.start()]:
                continue
            writes = len(re.findall(r"\b(?:appDB|db|\w*[Dd]ao\(\)|store|memoryStore)\s*\.\s*(?:delete\w*|insert\w*|add\w*|update\w*|clear\w*|remove\w*)\s*\(", fn))
            if writes >= 2 and not re.search(r"\b(?:withTransaction|runInTransaction|beginTransaction|transaction)\s*[({]", fn) \
                    and "@Transaction" not in text[max(0, base + fm.start() - 120):base + fm.start()]:
                add("FAIL", "L3", path, base and line_of(text, base + fm.start()) or 0,
                    f"{cm.group(1)}.{fm.group(1)}() makes {writes} writes with no transaction —"
                    f" a crash part-way leaves the store inconsistent")


def key(level, code, path, msg, root):
    """Stable identity for a finding: line numbers move, the defect does not."""
    return f"{level} {code} {os.path.relpath(path, root)} :: {msg}"


def main():
    args = [a for a in sys.argv[1:]]
    baseline_path = write_path = None
    if "--baseline" in args:
        i = args.index("--baseline"); baseline_path = args[i + 1]; del args[i:i + 2]
    if "--write-baseline" in args:
        i = args.index("--write-baseline"); write_path = args[i + 1]; del args[i:i + 2]
    root = args[0] if args else "."
    files = []
    for dirpath, _, names in os.walk(root):
        if "/build/" in dirpath or "/.git" in dirpath:
            continue
        if "/src/test/" in dirpath or "/src/androidTest/" in dirpath or "/tools/" in dirpath \
                or "/harness" in dirpath or "/stubs" in dirpath:
            continue          # test fixtures, harnesses and compile stubs are not the shipped store
        files += [os.path.join(dirpath, n) for n in names if n.endswith(".kt")]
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

    for e in entities:
        if not e["pk"]:
            add("FAIL", "L6", e["path"], e["line"], f"{e['cls']} has no primary key")

    if write_path:
        with open(write_path, "w", encoding="utf-8") as fh:
            for level, code, path, line, msg in FINDINGS:
                fh.write(key(level, code, path, msg, root) + "\n")
        print(f"baseline written to {write_path}: {len(FINDINGS)} findings")
        return 0

    if baseline_path is None and not write_path:
        beside = os.path.join(os.path.dirname(os.path.abspath(__file__)), "room_lint_baseline.txt")
        if os.path.exists(beside):
            baseline_path = beside          # a baseline next to the script needs no flag
    known = set()
    if baseline_path and os.path.exists(baseline_path):
        known = {l.strip() for l in open(baseline_path, encoding="utf-8") if l.strip()}

    for e in entities:
        if e.get("bounded"):
            print(f"[INFO] L2 {os.path.relpath(e['path'], root)}:{e['line']}"
                  f"\n        {e['cls']} is declared bounded, so its unbounded reads are allowed:"
                  f" {e['bounded']}")
    order = {"FAIL": 0, "WARN": 1, "INFO": 2}
    new_fails = 0
    seen = set()
    for level, code, path, line, msg in sorted(FINDINGS, key=lambda x: (order[x[0]], x[1], x[2], x[3])):
        k = key(level, code, path, msg, root)
        seen.add(k)
        state = "KNOWN" if k in known else "NEW"
        if state == "NEW" and level == "FAIL":
            new_fails += 1
        print(f"[{state}][{level}] {code} {os.path.relpath(path, root)}:{line}\n        {msg}")
    stale = sorted(known - seen)
    for k in stale:
        print(f"[STALE] {k}\n        in the baseline, no longer found — delete the line so the check guards it again")
    fails = sum(1 for f in FINDINGS if f[0] == "FAIL")
    warns = sum(1 for f in FINDINGS if f[0] == "WARN")
    infos = sum(1 for f in FINDINGS if f[0] == "INFO")
    print(f"\n{fails} failures ({new_fails} new), {warns} warnings, {infos} declarations, {len(files)} kotlin files,"
          f" {len(entities)} entities, {len(queries)} queries")
    if baseline_path:
        print("gate: " + ("FAILED on new findings" if new_fails else "passing, no new findings")
              + (f"; {len(stale)} stale baseline lines" if stale else ""))
    return 1 if new_fails else 0


if __name__ == "__main__":
    sys.exit(main())
