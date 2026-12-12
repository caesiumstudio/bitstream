# Add project specific ProGuard rules here.
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Keep source file + line numbers for readable release crash reports,
# but hide the original file name.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# --- Glide ---
# Glide generates an API and uses reflection; keep its module/annotation surface.
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule {
    <init>(...);
}
-keep public enum com.bumptech.glide.load.ImageHeaderParser$** {
    **[] $VALUES;
    public *;
}
-keep class com.bumptech.glide.load.data.ParcelFileDescriptorRewinder$InternalRewinder {
    *** rewind();
}

# --- AndroidX Leanback ---
# Leanback inflates views/presenters by name in places; keep its public widgets.
-keep class androidx.leanback.** { *; }
-dontwarn androidx.leanback.**
