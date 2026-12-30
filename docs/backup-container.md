# The backup container

One file he can move to a new phone, and one file a restore can refuse.

## Why one file and not two

The app has two SQLite files: `app-database` (chats, messages, folders, tasks, models, schema
version 4) and `sanad-memory-database` (the memory tables, schema version 1). Exporting them as two
files means they can be copied at different moments, so a restore can put a memory row in front of a
message that no longer exists. The container is one zip, written in one call, with both files inside
it, so the pair is either whole or absent.

It also carries the logical export. The two are not duplicates of each other:

| Part | Guarantee it gives |
| --- | --- |
| `databases/*` (the SQLite files, byte for byte) | an exact restore: what was there is what comes back |
| `logical/memory.json` (the existing `Backup.export` snapshot) | survives a schema change: the memory can be re-inserted by name after a migration the file copy cannot cross |

A restore that only carries the file copy cannot survive a schema bump. A restore that only carries
the JSON loses whatever the JSON does not model (chat timestamps, folders, task state). Both travel.

## Layout

```
manifest.json
databases/app-database
databases/app-database-wal            only when the file has bytes
databases/app-database-shm            only when the file has bytes
databases/sanad-memory-database
databases/sanad-memory-database-wal
databases/sanad-memory-database-shm
logical/memory.json
```

Zip, `manifest.json` written first. Entry names are fixed: a restore looks for these names and
nothing else, so a zip with a renamed or relocated database is refused rather than guessed at.

### manifest.json

```json
{
  "format": 1,
  "createdAt": 1767000000000,
  "app": { "versionCode": 18, "versionName": "18" },
  "databases": [
    {
      "name": "app-database",
      "schemaVersion": 4,
      "bytes": 245760,
      "sha256": "…",
      "wal": { "bytes": 0, "sha256": "" },
      "shm": { "bytes": 0, "sha256": "" },
      "tables": { "Chat": 12, "ChatMessage": 418, "Folder": 2, "LLMModel": 1, "Task": 0 }
    },
    {
      "name": "sanad-memory-database",
      "schemaVersion": 1,
      "bytes": 118784,
      "sha256": "…",
      "wal": { "bytes": 0, "sha256": "" },
      "shm": { "bytes": 0, "sha256": "" },
      "tables": { "segment": 96, "fact": 41, "entity_row": 17, "…": 0 }
    }
  ],
  "logical": { "schema": 1, "bytes": 91240, "segments": 96, "facts": 41, "versions": 41 }
}
```

The table list is read from `sqlite_master` at backup time
(`type='table' AND name NOT LIKE 'sqlite_%' AND name != 'room_master_table'`), not from a hardcoded
list, so the manifest describes the file that exists. The manifest is the thing a restore trusts, so
it must not be able to disagree with the bytes next to it: sizes and sha256 are computed from the
copied files, after the copy, not from the source files before it.

## Backup, in order

1. Checkpoint both open databases (`PRAGMA wal_checkpoint(TRUNCATE)`). Without this the `.db` file
   alone is missing the newest rows, which is exactly the data a backup exists to keep.
2. Copy each `.db`, and the `-wal` / `-shm` siblings when they still hold bytes.
3. Compute byte size, sha256 and per-table counts from the copies.
4. Read the logical snapshot through the existing `Backup.snapshot` call.
5. Write `manifest.json` first, then the parts, then close the zip. A zip that fails halfway has no
   manifest, so it reads as "not a backup" rather than as a backup with missing tables.

## Restore, in order, with the refusal at each step

Every refusal leaves the device exactly as it was. The messages are shown to him as they are.

| Check | Refusal |
| --- | --- |
| the zip opens and holds `manifest.json` | «الملف مش نسخة احتياطية. مغيرتش حاجة.» |
| `databases/app-database` present | «النسخة ناقصة قاعدة بيانات المحادثات. مغيرتش حاجة.» |
| `databases/sanad-memory-database` present | «النسخة ناقصة قاعدة بيانات الذاكرة. مغيرتش حاجة.» |
| each `schemaVersion` <= the version this build opens (4 and 1) | «النسخة دي من إصدار أحدث من التطبيق. حدّث التطبيق الأول.» |
| each extracted file's byte size and sha256 match the manifest | «الملف اتغيّر وهو بيتنقل. مغيرتش حاجة.» |
| each table's row count matches the manifest | «عدد السجلات مش زي اللي في النسخة. مغيرتش حاجة.» |
| the logical part parses, and is not empty over a non-empty store | «الملف ده فاضي…» (the check `Backup.restore` already makes) |

A newer schema is refused rather than opened: Room would throw on a file it does not know, and a
half-open is worse than a clear refusal.

### The swap

Both files are extracted and verified in a temp directory first. Only then:

1. close both Room instances;
2. move the current `app-database*` and `sanad-memory-database*` to a `.previous` set;
3. move both extracted files into `databases/`;
4. reopen and report counts.

If step 3 fails for either file, the `.previous` set is moved back before the failure is reported.
Success is reported only after both files are in place and reopened — never after one of them.
There is no cross-file transaction in SQLite, so "both or neither" is enforced here, in this order,
by the only code that can enforce it.

## What restore does not do

- It does not merge. Merging two histories of one fact is how a wrong value gets in; the logical
  restore replaces, and the file copy replaces.
- It does not decrypt. The container is a zip in app-private storage; the export path hands it to
  the user's own file picker.
- It does not trust the manifest over the bytes. Every number in the manifest is checked against the
  file it describes.
