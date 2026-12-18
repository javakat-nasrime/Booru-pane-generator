# Optional codecs that Commons Compress references but this app does not ship.
-dontwarn org.brotli.dec.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
# junrar logs through slf4j without a binding.
-dontwarn org.slf4j.**

# Archive libraries: keep them whole. They are small, and stripping them can't be checked without a device.
-keep class org.apache.commons.compress.archivers.zip.** { *; }
-keep class org.apache.commons.compress.archivers.sevenz.** { *; }
-keep class org.tukaani.xz.** { *; }
-keep class com.github.junrar.** { *; }
