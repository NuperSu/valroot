# Device sync

Android and desktop can share encrypted Valroot data through a WebDAV server you control. Open **Settings → Devices & Data → Sync with another device** and choose **Sync now**.

## Connect two devices

1. Update both devices to the same Valroot version. Choose a file URL in an existing folder on your WebDAV server, for example `https://dav.example.com/portfolios/valroot.valroot`.
2. On the first device, enter the URL, any required WebDAV credentials and a passphrase of at least 12 characters. Select **Sync now** to upload the first copy.
3. Enter the same URL and passphrase on the second device. Valroot can join a populated installation, including a portfolio restored from an earlier backup.
4. If sync flags a conflict, compare the device and server versions. A version may show that the record was removed. Choose a version for each record and select **Apply choices**. Valroot verifies that the versions still match the ones you reviewed.

Valroot merges source records and ledger revisions by record ID. It compares exchange corrections with the last shared version, even when the event time is unchanged. It rebuilds Solana and supported exchange wallet activity from the merged records and merges Bitcoin graph snapshots per wallet scope. Sync keeps the checkpoints that go with the selected records, so a later refresh may reread a period.

With a verified common snapshot, Valroot keeps independent edits to an account, portfolio or tracking source. For example, an account rename can merge with a change to its owner or an archive on the other device. Favorite additions and removals merge by coin instead of replacing the whole list. If both devices rename the same record, your choice changes its name without discarding unrelated edits. Deleting a record while the other device edits it still requires review. Concurrent hierarchy changes that would introduce an invalid relationship are rejected without changing either copy.

Valroot merges historical prices by provider series and observation time. The accepted coin link determines which CoinGecko series is active. Futures snapshots and refresh times can differ between devices.

Provider credentials, privacy lock and refresh consent stay with each installation. An encrypted portable backup can carry provider credentials for recovery. Each device asks for the WebDAV credentials and encryption passphrase at sync time.

## Server and recovery

Use HTTPS with a trusted certificate, strong ETags, and conditional PUT support. Valroot uses an exclusive file lock on servers that advertise WebDAV class 2. The URL must be the final file URL. The encrypted transfer limit is 256 MiB. The device caches a strong ETag separately from the encrypted snapshot. An unchanged server copy can skip the full download, but Valroot still verifies the passphrase by authenticating its saved copy. If the cache or validator is missing or damaged, it downloads and verifies the file again. A changed snapshot is still transferred in full; this is not a row-delta protocol.

Valroot keeps an encrypted copy of the last shared snapshot on each device. The database identifies that copy by its content hash, so a failed replacement leaves the previous merge history usable. Erasing local data removes these copies. The local and server archives stay in place during conflict review. If the previously linked server file disappears, recover its latest version or choose a fresh URL. Keep independent backups for recovery.


For each linked URL, a device remembers up to 32 earlier authenticated snapshots. If the server returns one of those versions again, Valroot asks before replacing any current data. This can also happen after a deliberate change that exactly reproduces an earlier snapshot; confirm the server version only if you want that older copy. A fresh device, a version this device never saw, or a version outside the remembered set cannot reliably detect a rollback. WebDAV ETags do not establish chronological history. Restore backups independently or use a new sync URL rather than relying on server rollback.
