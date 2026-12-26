-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-keep class io.rustics.gram.Native { *; }
-keep class io.github.pytgcalls.** { *; }

# If R8 merges these factories with unrelated classes, their nullable
# LogSessionId fields become Object. The generated check-cast fails on
# Android < 12 even when Media3 never enables platform diagnostics.
-keep,allowshrinking,allowobfuscation class androidx.media3.transformer.DefaultAssetLoaderFactory { *; }
-keep,allowshrinking,allowobfuscation class androidx.media3.transformer.ExoPlayerAssetLoader$Factory { *; }
