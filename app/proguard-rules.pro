# Keep Compose & Kotlin metadata clean for R8 optimization
-dontwarn kotlin.**

# Keep enum names intact for SharedPreferences JSON serialization
-keep enum com.literate.novel.** { *; }

# Strip debug & info logs in Release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}

# Keep Credential Manager & Google Identity providers for R8
-keep class androidx.credentials.playservices.** { *; }
-keep class androidx.credentials.CredentialProviderFactory { *; }
-keep class * implements androidx.credentials.CredentialProvider { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }

# JNI looks up ProgressCallback.onProgress by name from native code
-keep interface com.literate.novel.data.translate.VoxNexusEngine$ProgressCallback { *; }
-keep class * implements com.literate.novel.data.translate.VoxNexusEngine$ProgressCallback { *; }
