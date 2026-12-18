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
- **Contents browser:** thumbnail grid grouped by folder, full-screen viewer, long-press and drag to
  select ranges, and bulk actions (exclude non-images, animated images, first/last N pages per folder,
  small files, files matching a name filter) with undo. Excluded files are left out of the output.
- **Order:** natural sort by default (`2` before `10`, folder by folder), or archive order. With
  "Renumber files", pages are renamed `0001`, `0002`… per folder so every reader shows the same order.
- **Long strip layout:** stitches pages top to bottom into tall images. Width is the most common page
  width (or a fixed width), one strip per folder or one continuous strip, optional gap and colour.
  Pieces are split at the height limit (WebP 16000 px, JPEG 20000 px, lower on small heaps); only
  pages taller than the limit are cut.
- ZIP files are read in place. 7z and RAR are unpacked to cache when opened, for thumbnails and
  sorting; this needs free space equal to the unpacked size.
- The job runs in WorkManager with a progress notification, so it keeps running if you leave the app.
- Not supported: RAR5, password-protected archives.

## Build

Requires JDK 17+ and the Android SDK (platform 35, build-tools 35.0.0).

```
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew testDebugUnitTest assembleRelease
```

Unit tests include Robolectric tests that run the real Android image code (native graphics), render
the screens, and run the background job end to end. Pass `-Dscreenshots.dir=/some/dir` to save PNGs
of the screens.

Release builds use the debug key unless `keystore.properties` (storeFile, storePassword, keyAlias,
keyPassword) exists in this directory.
