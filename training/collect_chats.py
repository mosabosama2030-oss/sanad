#!/usr/bin/env python3
"""Turn exported sanad chats into a JSONL file a LoRA trainer can read.

What this does: reads the JSON export of the app's messages, groups them by chat, keeps the
conversations that look like real conversations, and writes one JSON object per conversation in
the standard chat format. It does not train anything.

Usage:
    python3 collect_chats.py messages.json out.jsonl
"""

import json
import sys

SYSTEM_PROMPT = (
    "إنت \"سند\"، مساعد شغال على الموبايل من غير نت. اتكلم مصري زي واحد صاحبه، "
    "وردودك قصيرة وعلى قد السؤال، ولو مش متأكد قول مش متأكد."
)

MIN_TURNS = 2          # a conversation needs at least one user turn and one answer
MIN_CHARS = 12         # skip one-word turns, they teach nothing
MAX_CHARS = 2000       # and skip giant pasted walls, they blow the context budget


def load_export(path):
    with open(path, encoding="utf-8") as handle:
        data = json.load(handle)
    # Accept either a bare list of messages or {"messages": [...]}.
    if isinstance(data, dict):
        data = data.get("messages") or data.get("chats") or []
    return data


def group_by_chat(messages):
    chats = {}
    for message in messages:
        chat_id = message.get("chatId", message.get("chat_id", 0))
        text = (message.get("message") or "").strip()
        if not text:
            continue
        chats.setdefault(chat_id, []).append(
            {
                "role": "user" if message.get("isUserMessage") else "assistant",
                "content": text,
            }
        )
    return chats


def clean(turns):
    kept = []
    for turn in turns:
        text = turn["content"]
        if len(text) < MIN_CHARS or len(text) > MAX_CHARS:
            continue
        kept.append(turn)
    # Conversations must start with the user, or the model learns to answer itself.
    while kept and kept[0]["role"] != "user":
        kept.pop(0)
    return kept


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        return 1
    source, target = sys.argv[1], sys.argv[2]
    chats = group_by_chat(load_export(source))
    written = 0
    seen = set()
    with open(target, "w", encoding="utf-8") as out:
        for _, turns in chats.items():
            turns = clean(turns)
            if len(turns) < MIN_TURNS:
                continue
            fingerprint = "|".join(turn["content"] for turn in turns)
            if fingerprint in seen:
                continue
            seen.add(fingerprint)
            record = {"messages": [{"role": "system", "content": SYSTEM_PROMPT}] + turns}
            out.write(json.dumps(record, ensure_ascii=False) + "\n")
            written += 1
    print(f"wrote {written} conversations to {target}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
