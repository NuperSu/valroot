# Encrypted backup format

A Valroot backup file is an encryption envelope around a stream of table rows. Export and restore both stream: neither holds the whole backup in memory, so backup size is limited by storage, not by memory. Earlier formats are not readable; there were no public releases that produced them.

Code: `core/…/backup/Backup.kt` (body), `ByteStreams.kt` (field encoding), and the envelope in `core/…/backup/BackupEncryption.kt` (common code, using the shared `Crypto` primitives).

## Envelope

```
header (34 bytes, authenticated with every chunk)
  5  magic        "VLRBK"
  1  version      3
  1  kdf          1 = PBKDF2-HMAC-SHA256
  4  iterations   big-endian, written as 600 000; accepted 100 000 – 10 000 000
  16 salt         random
  7  nonce prefix random
frames, repeated
  4  length       big-endian, 16 – 65 552
  n  AES-256-GCM ciphertext of one plaintext chunk (≤ 64 KiB) plus its 16-byte tag
```

- The key is PBKDF2-HMAC-SHA256 over the password and salt, using the iteration count from the header. Raising the default later keeps older files readable.
- The nonce of chunk *i* is `prefix ‖ i (4 bytes, big-endian) ‖ last`, where `last` is 1 only for the final chunk. The final chunk may be empty.
- The header is the additional authenticated data for every chunk.
- Consequences:
  - A wrong password fails on the first chunk.
  - Any changed byte fails that chunk.
  - Reordered chunks fail, because the counter is part of the nonce.
  - A file cut at a chunk boundary fails, because the new final chunk was not sealed as last. Data appended after the final chunk makes the real final chunk fail.
- Memory use is one chunk on each side.

## Body

A sequence of fields. Each field is a 4-byte big-endian length followed by that many UTF-8 bytes; a length of -1 is a null value.

```
"VALROOT-BACKUP" <body version> <schema user_version> <table count>
per durable table, in name order:
  <table> <column count> <column>...
  per row, in rowid order:  "R" <value>...
  "E" <row count>
body version 4 only: "CREDENTIALS" ["C" <key> <secret>]... "E"
"END"
```

- Backups export durable tables and skip device-local tables such as Bitcoin scan scratch tables, `market_feed_cache`, `device_settings`, `ledger_revision`, `holdings_projection_state` and `android_metadata`. The exporter rejects table names containing `secret` or `credential`, and rejects binary columns. When adding a table, either list it as exported in `BackupTest.everyTableIsDeliberatelyExportedOrExcluded` or add it to the exclusions in `PortableBackup`. Exclude tables that hold device-only or private data.
- Portable backups use body version 4 and include provider credentials inside the encrypted envelope. Restore seals them with the destination device key. If this device cannot open a saved credential, Valroot names the provider and asks for confirmation before saving a backup without that credential. Version 3 portable backups remain readable. Device-sync archives use body version 3 and omit credentials.
- **Export:** export runs inside one read transaction, so the snapshot is consistent, and pages rows by rowid.
- **Restore checks:** restore writes into a new staging database created by the current application. It rejects:
  - a schema version other than the app's;
  - an unknown table, or a missing table that every schema-6 database has (`PortableBackup.SCHEMA_TABLES`). A table added since without a schema change may be missing from a backup made by an earlier build; it starts empty;
  - an unknown or reordered column, or a missing column that must hold a value. A column added since that may stay empty, or has a default, may be missing; it takes that value;
  - tables out of order;
  - a mismatched subsystem `_schema` row;
  - a row count that does not match `E`;
  - anything after `END`;
  - a foreign-key violation.
- **Atomicity:** all inserts happen in one transaction, and the host replaces the live database only after the staging database passes.
- **Interrupted restore or sync.** At startup, each host removes abandoned staging databases, their SQLite side files and temporary sync archives before accepting new work.
- **After replacement:** the restored database is opened with SQLite's full `integrity_check` and `foreign_key_check`, which check its pages and indexes as stored.

## Hosts

The save and restore workflows ask for a file and stream it on a background thread.

- **Desktop:** a backup is written to a temporary file in the destination folder and moved into place, so a failure never leaves a partial backup.
- **Android:** a backup streams into the Storage Access Framework document, which is deleted if the export fails.
- **Restore failures:** restore messages report a wrong password, a damaged file or an unsupported version.
