# Valroot workspace redesign

The main workspace is organized around the three daily jobs: checking a portfolio,
looking up prices, and reviewing transactions. The redesign keeps the watch-only
model and the existing local database, portfolio history and import formats. It is
a Compose presentation update, not a change to ledger or price calculations.

## Where things moved

| Job | Narrow window and Android | Desktop |
| --- | --- | --- |
| Check value, holdings and pricing coverage | Portfolio | Portfolio |
| Find a coin or watchlist entry | Markets → Discover or Favorites | Markets → Discover or Favorites |
| Find a transaction | More → Activity → Search or Filters | Activity → Search or Filters |
| See allocation and reported performance | Analysis | Analysis |
| Manage accounts | More → Accounts | Accounts |
| Set preferences, providers and privacy | More → Settings sections | Settings |
| Change navigation shortcuts or the opening screen | More → Navigation | Settings → Navigation |
| Check what happened during price refresh | Settings → Display & preferences → Price refresh status | Same |

Mobile defaults to Portfolio, Markets, Analysis and More. Add Activity, Accounts,
Favorites or Alerts, reorder shortcuts, or reset them under Navigation. More always
stays accessible. The desktop sidebar keeps direct access to the remaining
destinations. Shortcut order and the chosen opening screen are local to each
installation when using WebDAV device sync, and are included in manual encrypted backups.

Portfolio value, its display currency and the amounts visibility control are above the chart.
The disclosure under the portfolio chart describes *change in value*, not investment return.
Missing prices and stale saved prices are not presented as zero. Accounts and Activity expose
routine details before source evidence or advanced tools. CSV import still shows a preview
before writing. Source disclosures and destructive confirmations are deliberate, not automatic.

## Visual system

The C01 mark uses `#38DC5B` against near black. The dark workspace uses layered neutral
surfaces, with green mostly identifying primary actions or selections. Light mode uses a
darker accent for contrast. Red and positive value colors are separate semantic roles;
movement direction is also available as a sign or text, not just a color. Numeric labels
use tabular figures where supported by the installed font. System, Dark and Light retain
their existing saved preference keys.

## Running and checking locally

Use JDK 25. For Android, install the SDK level and build tools configured in
[`androidApp/build.gradle.kts`](../androidApp/build.gradle.kts).

```sh
./gradlew :desktopApp:run --args=--demo
./gradlew :desktopApp:packageUberJarForCurrentOS
./gradlew :core:jvmTest :sharedUi:jvmTest :desktopApp:test :uiModel:test
./gradlew :androidApp:assembleDebug :androidApp:testDebugUnitTest
./gradlew -Pvalroot.signing=unsigned :androidApp:assembleRelease
```

On headless Linux run the UI tests with a working X display, such as Xvfb. To
run the standalone bundled JAR, use JDK 25:

```sh
java --enable-native-access=ALL-UNNAMED -jar Valroot-linux-x64-1.1.0.jar --demo
```

Use the demo or a disposable profile when comparing screenshots. The debug APK
is not a signed production update; do not uninstall an existing installation to
make room for it without exporting and verifying a backup first. No provider
contact should be required to inspect the demo. Verified builds and platform
limits are recorded in the delivery verification report.
