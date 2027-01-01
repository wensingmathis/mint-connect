# The application uses no reflection-based UI framework.
# Keep Bouncy Castle classes if minification is enabled by a downstream build.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
