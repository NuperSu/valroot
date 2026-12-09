# Device sync

Android and desktop can share an encrypted Valroot snapshot using a WebDAV server you control. Open **Settings → Devices & Data → Sync with another device**. Each sync starts when you choose **Sync now**.

## Connect two devices

1. Use the same version of Valroot on both devices. Choose a file URL in an existing folder on your WebDAV server, such as `https://dav.example.com/portfolios/valroot.valroot`. Start with an unused file name.
2. On the device holding your portfolio, enter the file URL, your WebDAV credentials if required, and an encryption passphrase of at least 12 characters. Sync to publish the first copy.
3. On a device with an empty Valroot portfolio, enter the same URL and passphrase and sync to load the shared copy. A device whose transferable data already matches the server can also join.
4. Sync the device you are leaving, then sync the device you are picking up before making changes. Keep scheduled wallet refresh and history pricing on one device if you regularly switch between devices.

The archive includes ledger history, imports, corrections, price history, portfolios, and saved provider progress. Provider credentials, device name, privacy lock, the Hide amounts preference, and refresh consent stay with each installation. The receiving device can display the shared portfolio without provider keys. Add the keys there if you also want to refresh from providers. Valroot asks for WebDAV credentials and the passphrase each time.

## When sync stops

If both devices have changed since the last sync, Valroot keeps both copies. Background refresh can create changes too. Keep encrypted backups from both devices before choosing a dataset or reconciling records manually. Valroot transfers the changed snapshot when only one copy changed. If the server file disappears after linking, recover its latest version or use a fresh URL to start another sync. To recover an older snapshot, restore it separately before starting sync at a fresh URL.

The server needs HTTPS with a trusted certificate, strong ETags on GET responses, and conditional PUT support for both creation and replacement. Use the final file URL, since redirects are refused. The encrypted transfer limit is 256 MiB. The server receives the encrypted archive and can see when it is accessed and its size. Keep independent backups for recovery.
