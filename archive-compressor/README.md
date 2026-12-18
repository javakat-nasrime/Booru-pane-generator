# Archive Compressor (Android)

Opens a ZIP/CBZ, 7z/CB7 or RAR4/CBR archive, re-encodes its images to WebP or JPEG, and saves a new
`.cbz`/`.zip` to `Downloads/Compressed`. The original is not changed.

- Presets: **Balanced** (default; WebP q80, shorter edge ≤ 2000 px), **Smallest** (WebP q70, ≤ 1400 px),
  **Compatible** (JPEG q85, original size), **Custom**.
- Before starting, the app re-encodes about 6 sample images to estimate the output size.
- An image is kept as-is unless re-encoding saves at least 10%. GIFs, animated WebP/PNG and non-image
  files are copied unchanged. `__MACOSX`, `.DS_Store`, `Thumbs.db` are removed.
- WebP is limited to 16383 px per side, so taller strips are written as JPEG. Transparent images
  are flattened onto white when the output is JPEG.
- The job runs in WorkManager with a progress notification, so it keeps running if you leave the app.
- Not supported: RAR5, password-protected archives.

## Build

Requires JDK 17+ and the Android SDK (platform 35, build-tools 35.0.0).

```
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew testDebugUnitTest assembleRelease
```

Release builds use the debug key unless `keystore.properties` (storeFile, storePassword, keyAlias,
keyPassword) exists in this directory.
