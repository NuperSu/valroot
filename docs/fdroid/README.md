# F-Droid submission

The [fdroiddata recipe](io.valroot.android.yml) builds the arm64-v8a APK for `io.valroot.android` with OpenJDK 25, Gradle and the Android SDK. The recipe labels optional hosted price and history providers `NonFreeNet`. Local records, imports, backups and exports work offline.

The [Fastlane listings](../../fastlane/metadata/android/) include English and Russian text and screenshots made with example data.

Tag the release commit `v1.1.0` and attach its signed APK to the GitHub release as `valroot-1.1.0-android.apk`. Copy the recipe to `fdroiddata/metadata/io.valroot.android.yml` and put the full release commit hash in `Builds.commit`. Run metadata lint and the fdroiddata build against the published commit before requesting inclusion.

F-Droid compares its unsigned build with Valroot's signed APK. Build the reference APK from the tagged source with the same OpenJDK and SDK versions. A successful comparison lets users update between GitHub and F-Droid with the same signing key.

See the [F-Droid inclusion policy](https://f-droid.org/docs/Inclusion_Policy/) for the public-development requirement and its exceptions.
