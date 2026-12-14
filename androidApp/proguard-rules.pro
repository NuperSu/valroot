# WorkManager creates workers by class name.
-keep class * extends androidx.work.ListenableWorker { <init>(...); }
# WorkManager's Room database is instantiated reflectively.
-keep class * extends androidx.room.RoomDatabase { <init>(); }

# bitcoin-kmp loads libsecp256k1 through JNI; native methods bind to these class and method names.
-keep class fr.acinq.secp256k1.** { *; }

# Drop Kotlin's Java-interop parameter/expression null-assertion strings in release builds.
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String);
}
