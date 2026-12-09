# Device sync

Android and desktop can share encrypted Valroot data through a WebDAV server you control. Open **Settings → Devices & Data → Sync with another device** and choose **Sync now**.

## Connect two devices

1. Update both devices to the same Valroot version. Choose a file URL in an existing folder on your WebDAV server, for example `https://dav.example.com/portfolios/valroot.valroot`.
2. On the first device, enter the URL, WebDAV credentials if required, and an encryption passphrase of at least 12 characters. Sync to publish the first copy.
3. Enter the same URL and passphrase on the second device. Valroot can join a populated installation, including a portfolio restored from an earlier backup.
4. When a sync asks about particular records, choose the device or server version for each and select **Apply choices**. Valroot verifies that those versions still match the ones you reviewed.

Sync combines shared source evidence and ledger revisions by record identity. Solana and supported exchange wallet activities are projected again from saved provider evidence. Valroot combines historical prices by provider series and observation time. Latest futures snapshots and refresh timestamps can differ independently. Source checkpoints follow their accepted records and may cause a later refresh to read a period again.

Provider credentials, privacy lock and refresh consent stay with each installation. An encrypted portable backup can carry provider credentials for recovery. Each device asks for the WebDAV credentials and encryption passphrase at sync time.

## Server and recovery

Use HTTPS with a trusted certificate, strong ETags, and conditional PUT support. Valroot uses an exclusive file lock on servers that advertise WebDAV class 2. The URL must be the final file URL. The encrypted transfer limit is 256 MiB.

Valroot keeps an encrypted copy of the last shared snapshot on each linked installation for resolving later changes. When review is needed, the local and server archives stay in place while you review the records. If the previously linked server file disappears, recover its latest version or choose a fresh URL. Keep independent backups for recovery.
