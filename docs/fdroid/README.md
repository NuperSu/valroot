# F-Droid submission

The [fdroiddata recipe](io.valroot.android.yml) builds `io.valroot.android` from the public Valroot repository with OpenJDK 25, Gradle and the Android SDK. The release APK targets arm64-v8a. Its size and single ABI do not require ABI splits. Optional hosted price and history providers are described under `NonFreeNet`. Local records, file imports, backups and exports work without those services.

The English and Russian listings live under [Fastlane](../../fastlane/metadata/android/). Store images use generated examples. Include the approved listing files in the commit that supplies the Android release.

For the initial submission, tag the release commit `v1.0.1` and publish its release-signed APK as `valroot-1.0.1-android.apk`. The recipe's reference URL follows the GitHub release asset naming convention. Replace the draft tag in `Builds.commit` with the full release commit hash when copying the recipe to `fdroiddata/metadata/io.valroot.android.yml`. Run the metadata checks and the fdroiddata build pipeline against that published revision before requesting inclusion.

The recipe asks F-Droid to verify the unsigned build against Valroot's signed release APK. Successful verification lets users update across GitHub and F-Droid with the same signing key. The reference binary must be built from the exact tagged source with matching OpenJDK and SDK versions. Use the build server's comparison before choosing a signing approach for the published listing.

See the [F-Droid inclusion policy](https://f-droid.org/docs/Inclusion_Policy/) for the public-development requirement and its exceptions.
