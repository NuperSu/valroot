# Device sync

Android and desktop can share encrypted Valroot data through a WebDAV server you control. Open **Settings → Devices & Data → Sync with another device** and choose **Sync now**.

## Connect two devices

1. Update both devices to the same Valroot version. Choose a file URL in an existing folder on your WebDAV server, for example `https://dav.example.com/portfolios/valroot.valroot`.
2. On the first device, enter the URL, any required WebDAV credentials and a passphrase of at least 12 characters. Select **Sync now** to upload the first copy.
3. Enter the same URL and passphrase on the second device. Valroot can join a populated installation, including a portfolio restored from an earlier backup.
4. If sync flags a conflict, compare the device and server versions. A version may show that the record was removed. Choose a version for each record and select **Apply choices**. Valroot verifies that the versions still match the ones you reviewed.

Valroot merges source records and ledger revisions by record ID. It compares exchange corrections with the last shared version, even when the event time is unchanged. It rebuilds Solana and supported exchange wallet activity from the merged records and merges Bitcoin graph snapshots per wallet scope. Sync keeps the checkpoints that go with the selected records, so a later refresh may reread a period.

Valroot merges historical prices by provider series and observation time. The accepted coin link determines which CoinGecko series is active. Futures snapshots and refresh times can differ between devices.

Provider credentials, privacy lock and refresh consent stay with each installation. An encrypted portable backup can carry provider credentials for recovery. Each device asks for the WebDAV credentials and encryption passphrase at sync time.

## Server and recovery

Use HTTPS with a trusted certificate, strong ETags, and conditional PUT support. Valroot uses an exclusive file lock on servers that advertise WebDAV class 2. The URL must be the final file URL. The encrypted transfer limit is 256 MiB.

Valroot keeps an encrypted copy of the last shared snapshot on each device. The database identifies that copy by its content hash, so a failed replacement leaves the previous merge history usable. Erasing local data removes these copies. The local and server archives stay in place during conflict review. If the previously linked server file disappears, recover its latest version or choose a fresh URL. Keep independent backups for recovery.
