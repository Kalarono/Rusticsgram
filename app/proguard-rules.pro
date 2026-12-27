-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-keep class io.rustics.gram.Native { *; }
-keep class io.github.pytgcalls.** { *; }

# The local report uses only this fixed set of recognizable frames.
# Native is already kept above. Never include arbitrary method names.
-keepnames class io.rustics.gram.MainActivity {
    void onCreate(...);
    void onPause();
    void onDestroy();
    void onActivityResult(...);
    void onEvent(...);
    void connect();
}
-keepnames class io.rustics.gram.Conversation {
    void openItem(...);
    void chatMenu();
    void actions(...);
    void openSharedMedia(...);
}
-keepnames class io.rustics.gram.AppSettings { void show(...); }
-keepnames class io.rustics.gram.RusticsApp { void onCreate(); }

# If R8 merges these factories with unrelated classes, their nullable
# LogSessionId fields become Object. The generated check-cast fails on
# Android < 12 even when Media3 never enables platform diagnostics.
-keep,allowshrinking,allowobfuscation class androidx.media3.transformer.DefaultAssetLoaderFactory { *; }
-keep,allowshrinking,allowobfuscation class androidx.media3.transformer.ExoPlayerAssetLoader$Factory { *; }
