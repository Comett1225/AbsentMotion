# iOS spike (6.0, phase 1)

## Summary

The shared Kotlin code (`shared/kotlin`, 366 files, about 88,600 lines) compiles for iOS with Kotlin/Native once the Java and Android
pieces it uses are supplied as iOS stand-ins. Compiling for `iosSimulatorArm64` works with Kotlin 2.4.21 and Compose Multiplatform
1.10.3; making the library needed no Xcode, linking an app does.

- **Before any stand-ins:** 19,769 compiler errors in 305 of the 366 files.
- **Now:** 1,507 errors in 136 files, after 96 stand-in files (about 8,800 lines) in `ios/src/standins/kotlin`.
- **What is left** is almost all one thing: the app's own platform layer, the iOS twin of what `pc/src/standins/kotlin/app/absentmotion/**`
  and `pc/src/main` give the desktop app (engine thread, native engine calls, audio decoding, the export pipeline, camera, help page,
  effect pictures). That is the "core app" work of phase 2, not an unknown any more. The only other gap is the QR code library (zxing,
  2 files).
- Every `java.*`, `javax.*`, `android.*`, `androidx.*`, `org.json` and `org.xmlpull` name the shared code uses now resolves on iOS.
  The stand-ins themselves compile with no errors.

The prototype app also runs: a SwiftUI shell (Liquid Glass tab bar and toolbar button from the iOS 27 SDK, deployment target iOS 17)
hosts a Compose screen that shows a frame of `testdata/scenes/shapes.xml` drawn by the C++ engine through Metal, animated with a
time slider, about 3 to 5 ms per 540x960 frame in the Simulator. It ran on iPhone 18 Pro, iPhone Air and iPad Pro 11-inch simulators.

Verdict on the big unknown: **go.** Java and Android calls are not a blocker. They cost a stand-in layer of about the same size as the
desktop one, and most of it is now written.

## How the stand-ins work

- `java/**`, `javax/**`: native versions of the Java classes the shared code uses (files, streams, `RandomAccessFile`, `ByteBuffer`,
  `FileChannel`, `Files`, charsets, `Locale`, `UUID`, `Base64`, `TreeMap`, `PriorityQueue`, `IdentityHashMap`, the concurrency
  classes and executors, atomics, locks, `java.time`, `Collator`, `NumberFormat`, `BreakIterator`, `Normalizer`, `BigDecimal`,
  `MessageDigest` (CommonCrypto), HMAC-SHA256, `SecureRandom`, zip/gzip/deflate (zlib), `URI`/`URL`/`HttpURLConnection` (NSURLSession),
  `URLEncoder`/`URLDecoder`, `InetAddress`). Built on POSIX and Foundation.
- `kotlin/**`: the names the JVM imports by default but Kotlin/Native does not (`Thread`, `System`, `Math`, `Runtime`, `Integer`,
  `Character`, `synchronized`, `@Synchronized`, `@Volatile`, `@JvmStatic`, `String.format`, `Charsets`, `String(bytes, charset)`,
  `toByteArray(charset)`, `kotlin.concurrent.thread`, `withLock`, `Dispatchers.IO`, `javaClass`, `::class.java`, `File`/`InputStream`
  extensions, `removeIf`, `putIfAbsent`, `sortedSetOf`...). They live in the `kotlin` package so the shared code needs no new imports;
  this needs the compiler flag `-Xallow-kotlin-package` (set in `ios/build.gradle.kts`).
- `android/**`, `androidx/**`: the desktop app's stand-ins copied where they were portable, rewritten where they used AWT or Swing
  (bitmaps now sit on Skia, main-thread posts on GCD), plus compile-only versions of the Android-only APIs the shared code mentions
  on paths iOS will not take (`MediaCodec`, `MediaMuxer`, `MediaExtractor`, OpenGL ES, EGL, `ImageReader`, `WebView`...). Those
  throw "not available on iOS" if called.
- `org/json`, `org/xmlpull`: a small JSON library with Android's behaviour and a small XML pull parser for project files.
- `app/absentmotion/**`: the start of the iOS platform layer (`IosPlatform.kt`, made from `DesktopPlatform.kt`), the string tables
  and i18n, and a few host objects (`app.absentmotion.ios`).

### Known gaps in the stand-ins (to fix in phase 2)

- `@Synchronized` does nothing on iOS (55 functions lose their lock). `synchronized(x)` uses 64 shared recursive locks picked by
  identity hash. The concurrent collections are lock-based and their views are live, not snapshots. Fine for a prototype; the
  55 `@Synchronized` functions should become `synchronized` blocks in shared code.
- `HttpURLConnection` downloads the whole body to a temporary file before the stream opens, so download progress jumps.
- No AES-GCM `Cipher` and no sockets yet: "Send to computer/phone" (DeviceLink) will not work.
- `external fun` (47 in 9 shared files: AI, captions, noise reduction, FX rack, encoder copy, decoded frames, faces, tracker,
  Python) compiles but has no implementation on iOS; these need small `*Native` objects backed by the C bridge.
- `NetworkInterface`, `MediaCodec`, `MediaExtractor`, `MediaMetadataRetriever`, `MediaPlayer` are compile-only.

## Counts

| Step | Errors | Files with errors |
|---|---:|---:|
| No stand-ins | 19,769 | 305 |
| `java.*`, the `kotlin` defaults, JSON, XML parser, first Android stand-ins copied from the desktop app | 4,543 | 206 |
| + the rest of the Android stand-ins, i18n, the iOS platform file | 1,587 | 154 |
| + fixes to the stand-ins | 1,507 | 136 |

Constructs counted in `shared/kotlin` (from the source, not the compiler):
`external fun` 47 in 9 files; `synchronized(...)` 55; `@Synchronized` 55; `@Volatile` 80; `javaClass` / `::class.java` 15;
`System.*` 195 (107 `nanoTime`, 46 `currentTimeMillis`, 17 `arraycopy`, 16 `getProperty`, 4 `loadLibrary`); `Math.*` 89;
`Thread` 28; `String.format` / `.format(` 84; `Charsets` 46; `@JvmStatic` 18.

### What was missing at the start (unresolved imports, by kind)

## java/javax: 105 distinct imports, 137 files
java.io.BufferedInputStream, java.io.BufferedOutputStream, java.io.ByteArrayOutputStream, java.io.Closeable, java.io.DataInputStream, java.io.DataOutputStream, java.io.EOFException, java.io.File, java.io.FileDescriptor, java.io.FileNotFoundException, java.io.FileOutputStream, java.io.FilterInputStream, java.io.IOException, java.io.InputStream, java.io.InterruptedIOException, java.io.OutputStream, java.io.RandomAccessFile, java.io.Serializable, java.math.BigDecimal, java.math.MathContext, java.net.ConnectException, java.net.HttpURLConnection, java.net.Inet4Address, java.net.Inet6Address, java.net.InetAddress, java.net.InetSocketAddress, java.net.NetworkInterface, java.net.NoRouteToHostException, java.net.ServerSocket, java.net.Socket, java.net.URI, java.net.URL, java.net.URLDecoder, java.net.URLEncoder, java.net.UnknownHostException, java.nio.ByteBuffer, java.nio.ByteOrder, java.nio.MappedByteBuffer, java.nio.channels.FileChannel, java.nio.file.FileAlreadyExistsException, java.nio.file.Files, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.security.DigestInputStream, java.security.GeneralSecurityException, java.security.MessageDigest, java.security.SecureRandom, java.text.Collator, java.text.Normalizer, java.text.NumberFormat, java.text.SimpleDateFormat, java.time.Instant, java.time.LocalDate, java.time.LocalDateTime, java.time.OffsetDateTime, java.time.ZoneId, java.time.ZoneOffset, java.time.format.DateTimeFormatter, java.time.format.DecimalStyle, java.time.format.FormatStyle, java.util.Arrays, java.util.Base64, java.util.Collections, java.util.Date, java.util.Locale, java.util.PriorityQueue, java.util.UUID, java.util.concurrent.CancellationException, java.util.concurrent.CompletableFuture, java.util.concurrent.ConcurrentHashMap, java.util.concurrent.CountDownLatch, java.util.concurrent.ExecutionException, java.util.concurrent.Executors, java.util.concurrent.Future, java.util.concurrent.LinkedBlockingQueue, java.util.concurrent.ScheduledExecutorService, java.util.concurrent.ScheduledFuture, java.util.concurrent.Semaphore, java.util.concurrent.TimeUnit, java.util.concurrent.TimeoutException, java.util.concurrent.atomic.AtomicBoolean, java.util.concurrent.atomic.AtomicInteger, java.util.concurrent.atomic.AtomicLong, java.util.concurrent.atomic.AtomicReference, java.util.concurrent.locks.ReentrantLock, java.util.function.IntConsumer, java.util.zip.CRC32, java.util.zip.Deflater, java.util.zip.DeflaterOutputStream, java.util.zip.GZIPInputStream, java.util.zip.Inflater, java.util.zip.ZipEntry, java.util.zip.ZipFile, java.util.zip.ZipInputStream, java.util.zip.ZipOutputStream, javax.crypto.Cipher, javax.crypto.Mac, javax.crypto.spec.GCMParameterSpec, javax.crypto.spec.SecretKeySpec, javax.net.ssl.HttpsURLConnection, javax.net.ssl.SSLException, javax.net.ssl.SSLHandshakeException, javax.net.ssl.SSLKeyException, javax.net.ssl.SSLPeerUnverifiedException

## app platform layer (AndroidPlatform/DesktopPlatform equivalents): 91 distinct imports, 201 files
app.absentmotion.ai.BackgroundRemoval, app.absentmotion.audio.PcmChunk, app.absentmotion.audio.PcmDecoder, app.absentmotion.audio.PcmSource, app.absentmotion.engine.EngineThread, app.absentmotion.engine.NativeEngine, app.absentmotion.export.AudioMix, app.absentmotion.export.ExportAudio, app.absentmotion.export.ExportDebug, app.absentmotion.export.ExportRun, app.absentmotion.export.FloatMix, app.absentmotion.export.MediaStoreExport, app.absentmotion.export.NotifyAsk, app.absentmotion.export.createAudioEncoder, app.absentmotion.export.drain, app.absentmotion.export.exportAudio, app.absentmotion.export.feedAudio, app.absentmotion.export.freeSpace, app.absentmotion.export.holdingVideo, app.absentmotion.export.openVideoEncoder, app.absentmotion.i18n.AppLanguage, app.absentmotion.i18n.AppText, app.absentmotion.i18n.Ltr, app.absentmotion.i18n.UiText, app.absentmotion.i18n.applyLanguage, app.absentmotion.i18n.currentLanguage, app.absentmotion.i18n.text, app.absentmotion.i18n.txt, app.absentmotion.platform.ActivityResultContracts, app.absentmotion.platform.BackHandler, app.absentmotion.platform.Bitmap, app.absentmotion.platform.BitmapFactory, app.absentmotion.platform.Color, app.absentmotion.platform.ContentResolver, app.absentmotion.platform.Context, app.absentmotion.platform.DialogStatusBarIcons, app.absentmotion.platform.EffectPicture, app.absentmotion.platform.Hint, app.absentmotion.platform.LocalContext, app.absentmotion.platform.Log, app.absentmotion.platform.Matrix, app.absentmotion.platform.PlatformFeatures, app.absentmotion.platform.Speech, app.absentmotion.platform.SystemClock, app.absentmotion.platform.Toast, app.absentmotion.platform.Uri, app.absentmotion.platform.ViewConfiguration, app.absentmotion.platform.alias, app.absentmotion.platform.appVersion, app.absentmotion.platform.asImageBitmap, app.absentmotion.platform.captionTextHeight, app.absentmotion.platform.compressVideoOnDesktop, app.absentmotion.platform.deviceSounds, app.absentmotion.platform.drain, app.absentmotion.platform.drawLiveStroke, app.absentmotion.platform.encodeRgba, app.absentmotion.platform.extractAudioOnDesktop, app.absentmotion.platform.hardware, app.absentmotion.platform.intOr, app.absentmotion.platform.linkMediaFolder, app.absentmotion.platform.loadCaptionLibrary, app.absentmotion.platform.makeProxyOnDesktop, app.absentmotion.platform.mergeOnDesktop, app.absentmotion.platform.numberOf, app.absentmotion.platform.rawFrameImage, app.absentmotion.platform.readAtMost, app.absentmotion.platform.readInto, app.absentmotion.platform.readPreviewPixel, app.absentmotion.platform.readSoundCover, app.absentmotion.platform.releaseFrameImage, app.absentmotion.platform.rememberDocumentPicker, app.absentmotion.platform.rememberLauncherForActivityResult, app.absentmotion.platform.rememberMediaPicker, app.absentmotion.platform.rememberStorageAccess, app.absentmotion.platform.rememberVideosPicker, app.absentmotion.platform.resizeCursor, app.absentmotion.platform.sampledBitmap, app.absentmotion.platform.scaledFrame, app.absentmotion.platform.shareExport, app.absentmotion.platform.sheetDialogProperties, app.absentmotion.platform.slotPicture, app.absentmotion.platform.startAudioTake, app.absentmotion.platform.tileFrame, app.absentmotion.platform.trimCopyOnDesktop, app.absentmotion.platform.versionCodeLong, app.absentmotion.platform.versionName, app.absentmotion.platform.videoDownloader, app.absentmotion.platform.webpFormat, app.absentmotion.platform.xmlParser, app.absentmotion.ui.camera.CameraScreen, app.absentmotion.ui.home.HelpScreen

## android: 74 distinct imports, 100 files
android.Manifest, android.annotation.SuppressLint, android.app.Activity, android.app.ActivityManager, android.app.ApplicationExitInfo, android.content.ClipData, android.content.ClipboardManager, android.content.ContentResolver, android.content.ContentUris, android.content.Context, android.content.Intent, android.content.IntentFilter, android.content.SharedPreferences, android.content.pm.PackageManager, android.database.ContentObserver, android.graphics.Bitmap, android.graphics.BitmapFactory, android.graphics.Canvas, android.graphics.ImageDecoder, android.graphics.ImageFormat, android.graphics.Matrix, android.graphics.PointF, android.graphics.Rect, android.graphics.SurfaceTexture, android.graphics.Typeface, android.graphics.drawable.AnimatedImageDrawable, android.graphics.drawable.BitmapDrawable, android.graphics.drawable.Drawable, android.graphics.fonts.Font, android.hardware.HardwareBuffer, android.media.FaceDetector, android.media.Image, android.media.ImageReader, android.media.ImageWriter, android.media.MediaCodec, android.media.MediaCodecInfo, android.media.MediaCodecList, android.media.MediaExtractor, android.media.MediaFormat, android.media.MediaMetadataRetriever, android.media.MediaMuxer, android.media.MediaPlayer, android.net.ConnectivityManager, android.net.NetworkCapabilities, android.net.Uri, android.opengl.EGL14, android.opengl.EGLExt, android.opengl.GLES11Ext, android.opengl.GLES20, android.os.BatteryManager, android.os.Build, android.os.Environment, android.os.Handler, android.os.HandlerThread, android.os.Looper, android.os.PowerManager, android.os.Process, android.os.SystemClock, android.provider.MediaStore, android.provider.OpenableColumns, android.provider.Settings, android.system.Os, android.util.Log, android.util.LruCache, android.util.Size, android.view.Choreographer, android.view.Surface, android.view.TextureView, android.webkit.RenderProcessGoneDetail, android.webkit.WebResourceRequest, android.webkit.WebView, android.webkit.WebViewClient, android.widget.ImageView, android.widget.Toast

## third-party JVM libraries: 18 distinct imports, 29 files
com.google.zxing.BarcodeFormat, com.google.zxing.BinaryBitmap, com.google.zxing.DecodeHintType, com.google.zxing.EncodeHintType, com.google.zxing.LuminanceSource, com.google.zxing.RGBLuminanceSource, com.google.zxing.ReaderException, com.google.zxing.Result, com.google.zxing.common.HybridBinarizer, com.google.zxing.multi.GenericMultipleBarcodeReader, com.google.zxing.multi.qrcode.QRCodeMultiReader, com.google.zxing.qrcode.QRCodeReader, com.google.zxing.qrcode.QRCodeWriter, com.google.zxing.qrcode.decoder.ErrorCorrectionLevel, org.json.JSONArray, org.json.JSONObject, org.json.JSONTokener, org.xmlpull.v1.XmlPullParser

## androidx (Android-only parts): 17 distinct imports, 153 files
androidx.activity.compose.LocalActivity, androidx.activity.compose.rememberLauncherForActivityResult, androidx.activity.result.PickVisualMediaRequest, androidx.activity.result.contract.ActivityResultContracts, androidx.annotation.Keep, androidx.annotation.StringRes, androidx.compose.ui.graphics.asImageBitmap, androidx.compose.ui.platform.LocalConfiguration, androidx.compose.ui.platform.LocalContext, androidx.compose.ui.platform.LocalView, androidx.compose.ui.res.pluralStringResource, androidx.compose.ui.res.stringResource, androidx.compose.ui.viewinterop.AndroidView, androidx.core.content.FileProvider, androidx.core.net.toUri, androidx.core.view.WindowInsetsControllerCompat, androidx.exifinterface.media.ExifInterface

## Kotlin/coroutines JVM-only: 4 distinct imports, 13 files
kotlin.concurrent.thread, kotlin.concurrent.withLock, kotlinx.coroutines.asCoroutineDispatcher, kotlinx.coroutines.runInterruptible

### What is still missing (unresolved imports, by kind)

## app platform layer (AndroidPlatform/DesktopPlatform equivalents): 29 distinct imports, 49 files
app.absentmotion.ai.BackgroundRemoval, app.absentmotion.audio.PcmChunk, app.absentmotion.audio.PcmDecoder, app.absentmotion.audio.PcmSource, app.absentmotion.engine.EngineThread, app.absentmotion.engine.NativeEngine, app.absentmotion.export.AudioMix, app.absentmotion.export.ExportAudio, app.absentmotion.export.ExportDebug, app.absentmotion.export.ExportRun, app.absentmotion.export.FloatMix, app.absentmotion.export.MediaStoreExport, app.absentmotion.export.NotifyAsk, app.absentmotion.export.createAudioEncoder, app.absentmotion.export.drain, app.absentmotion.export.exportAudio, app.absentmotion.export.feedAudio, app.absentmotion.export.freeSpace, app.absentmotion.export.holdingVideo, app.absentmotion.export.openVideoEncoder, app.absentmotion.platform.EffectPicture, app.absentmotion.platform.compressVideoOnDesktop, app.absentmotion.platform.extractAudioOnDesktop, app.absentmotion.platform.makeProxyOnDesktop, app.absentmotion.platform.mergeOnDesktop, app.absentmotion.platform.startAudioTake, app.absentmotion.platform.trimCopyOnDesktop, app.absentmotion.ui.camera.CameraScreen, app.absentmotion.ui.home.HelpScreen

## third-party JVM libraries: 14 distinct imports, 2 files
com.google.zxing.BarcodeFormat, com.google.zxing.BinaryBitmap, com.google.zxing.DecodeHintType, com.google.zxing.EncodeHintType, com.google.zxing.LuminanceSource, com.google.zxing.RGBLuminanceSource, com.google.zxing.ReaderException, com.google.zxing.Result, com.google.zxing.common.HybridBinarizer, com.google.zxing.multi.GenericMultipleBarcodeReader, com.google.zxing.multi.qrcode.QRCodeMultiReader, com.google.zxing.qrcode.QRCodeReader, com.google.zxing.qrcode.QRCodeWriter, com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

Most of the remaining errors that are not import lines are follow-on errors from these names (for example "cannot infer type"
where a value comes from `PcmDecoder`).

## Building

The spike compile (no Xcode needed):

    ./gradlew -p ios :compileKotlinIosSimulatorArm64

## Prototype (phase 1, step 2)

| Part | Where | State |
|---|---|---|
| Skia for the iOS Simulator (arm64, Metal, FreeType files, ICU, HarfBuzz, skparagraph) | built outside the repo with GN | builds |
| Engine as `AmEngine.framework` (shared/cpp engine sources + a small C bridge) | `ios/native` | builds, draws the test scene through Metal |
| Kotlin prototype framework `AmProto.framework` (Compose screen + cinterop to the C bridge) | `ios/proto` | links for `iosSimulatorArm64` |
| SwiftUI app, signing off, Simulator only | `ios/App` | builds with `xcodebuild`, runs |

The C bridge (`ios/native/am_ios.h`) has seven calls: create, destroy, GPU name, set scene XML, scene width, scene height, render RGBA.
It renders into a Metal render target and reads the pixels back; drawing straight into a `CAMetalLayer` is the next step.

**Two Skia copies in one app.** Compose's Skia (inside `AmProto`) and the engine's Skia (inside `AmEngine`) live in one process without
trouble. The engine is its own dynamic framework built with hidden symbols and an export list, so it exports only the seven `am_ios_*`
calls; all of its Skia stays private (about 12,500 local Skia symbols, none exported). So the two copies never meet at link or load time.
Cost: about 18 MB for the engine framework (Simulator debug build), on top of Compose's framework.

Not done yet in the prototype: FFamp and its codec libraries for iOS (VideoToolbox decode of one clip), Skia and the engine for real
devices (`iphoneos`), and a device run.

### Building the prototype

1. Skia for the Simulator: `bin/gn gen <out>` in the Skia folder with the macOS arguments (`out/mac-ft-arm64/args.gn`) changed to
   `target_os = "ios"` plus `ios_use_simulator = true`, `ios_min_target = "17.0"`, `skia_ios_use_signing = false`, then
   `ninja -C <out> -j4 libskia.a libskshaper.a libskparagraph.a libskunicode_icu.a libskunicode_core.a pathops libskcms.a libharfbuzz.a
   libicu.a libpng.a libjpeg.a libwebp.a libwuffs.a libzlib.a libexpat.a libfreetype2.a`.
2. `AM_SKIA_LIBS=<out> ios/build.sh iphonesimulator`: builds `AmEngine.framework`, links `AmProto.framework` with Gradle, then builds the
   app with `xcodebuild` (signing off). It prints the path of `AbsentMotion.app`.
3. `xcrun simctl install <device> <app>` and `xcrun simctl launch <device> app.absentmotion.ios`.

The app icon (`ios/App/AbsentMotion/Assets.xcassets/AppIcon.appiconset`: one 1024 image plus dark and tinted) is drawn from
`tools/icon/make_icon.py` by `python3 ios/icon.py`.

Compose for iOS needs `CADisableMinimumFrameDurationOnPhone` in the app's Info.plist (`ios/App/AbsentMotion/Info.plist`); without it
the app stops a few seconds after launch.

## Go / no-go for 6.0

- **Java and Android calls (the big unknown):** solved in principle; the stand-in layer exists and compiles.
- **Engine on iOS with Metal:** works in the Simulator.
- **Two Skia copies:** solved by the separate engine framework.
- **Still to build for a full app:** the iOS platform layer (engine thread, native engine calls, audio decode and playback, the export
  pipeline with VideoToolbox, pickers, camera, help, effect pictures), FFamp for iOS, the device build, and testing on a real device.
  The desktop layer that does the same job is about 7,500 lines plus its native code; much of it can be shared with iOS.

My read: a **full iOS app in 6.0 (17 December) is possible but tight**; an **iOS Preview in 6.0** (open, edit and play projects with
pictures, shapes and text; export later) is safe, with the full app in 6.0.x.


## Stage 1: the real app (3 December 2026)

The real AbsentMotion app now runs in the iOS Simulator: Home with the projects, the phone editor with timeline, tools and the
preview drawn by the C++ engine (Metal), playback, picture layers, sound waveforms and video layers decoded by FFamp through
VideoToolbox. Compile errors: **1,507 → 0**; the whole of `shared/kotlin` is in the app.

How it fits together:

- **Engine and FFamp:** `ios/native` builds `AmEngine.framework` from the same files as the desktop library: `shared/cpp`,
  `pc/native/desktop_jni.cpp`, `priority.cpp`, `video_ffamp.cpp`, `media_ffamp.cpp`, `macos/native/gpu_metal.mm`,
  `video_ffamp.mm` and FFamp. They compile unchanged against `ios/native/jni/jni.h`, a small JNI stand-in (strings, arrays,
  progress callbacks as plain C structs). `ffamp_ios.cpp` stands in for the macOS-only camera and for Opus.
- **Kotlin side of the bridge:** `ios/native/jni_bridge.py` reads the JNI functions and the desktop `external fun` lists and writes
  `am_desktopnative.h`, `am_ffampnative.h` (for cinterop) and the iOS `DesktopNative` / `FfampNative` objects with the same calls as
  the desktop ones. `ios/native/build.sh` runs it, so new desktop calls show up as build errors.
- **Desktop stand-ins reused:** `ios/build.gradle.kts` copies a list of `pc/src/standins` files (engine thread, export, PCM decoder,
  probing, thumbnails, frame reader, FFamp engine…) into the build unchanged, with a few line fixes for Kotlin/Native. iOS-only
  versions live in `ios/src/standins/kotlin/app/absentmotion/**` (NativeEngine, DeskOs, DeskOutput on AudioQueue, help page in
  WKWebView, the app shell `ios/IosApp.kt`).
- **`@Synchronized`** is real: the build rewrites `shared/kotlin` into `build/generated/shared` with each `@Synchronized` body inside
  `synchronized(this)` (top-level functions get a per-file lock object). The same step turns the shared `external fun`s that iOS
  does not have yet (AI, captions, noise reduction, FX rack, tracker, faces, encoder copy, decoded frames, Python) into functions
  that throw a clear error.
- **Storage:** projects in the app's Documents folder (`Context.filesDir`); sample projects from `testdata/scenes` with their media
  are added on first start. Paths into an old app container are mapped to the current one (iOS moves it on reinstall).
- **Preview:** the desktop path: the engine renders on Metal and reads the pixels back into a Skia bitmap that Compose shows.
  Drawing straight into a `CAMetalLayer` under Compose is the faster step for later.
- **Shell:** SwiftUI `TabView` (Projects with the Compose app, Help with the guide in WKWebView), Liquid Glass on iOS 26; the tab
  bar hides while the editor is open.

Build and run (Simulator):

    AM_SKIA_LIBS=<Simulator Skia out folder> sh ios/native/build.sh iphonesimulator
    ./gradlew -p ios :linkDebugFrameworkIosSimulatorArm64 -PamNativeOut=$PWD/ios/build/native
    xcodebuild -project ios/App/AbsentMotion.xcodeproj -scheme AbsentMotion -sdk iphonesimulator -configuration Debug \
        -derivedDataPath <DerivedData> AM_NATIVE_OUT=$PWD/ios/build/native CODE_SIGNING_ALLOWED=NO build

## Stage 2: iOS integration (3 December 2026)

How it fits together:

- **Storage.** `Context.filesDir` is `Library/Application Support/AbsentMotion/files` (recovery copies, fonts, models, presets,
  settings); `cacheDir` is `Library/Caches/AbsentMotion`. `Documents` holds only what people see in the Files app under
  "On My iPhone › AbsentMotion": `Projects`, `Media` (the files projects use) and `Exports`. `files/projects` and `files/media` are
  relative symlinks into `Documents`, so the shared `ProjectStore` and the media checks work unchanged. `UIFileSharingEnabled` and
  `LSSupportsOpeningDocumentsInPlace` are on.
- **Moved containers.** iOS gives the app a new container folder on reinstall. `java.io.File` maps a path into an old container to
  the current one only when that container was one of this app's own (`Application Support/AbsentMotion/homes` lists every home the
  app has had), so files picked from other apps' folders are never rewritten.
- **Native bridge.** Kotlin declares `IosNative` (`ios/src/standins/kotlin/app/absentmotion/ios/Native.kt`); `App/AbsentMotion/Native.swift`
  implements it and `App.swift` hands it to `IosHost.native` at start. It covers Apple's Photos picker (PHPicker, several items,
  videos, GIFs, Live Photos as their video, HEIC and other picture formats turned into JPEG), the Files picker (UIDocumentPicker,
  copies into `Caches/picked`), folder links (security-scoped bookmarks, kept in the `folders` settings), the in-app Photos grid
  (PHAsset rows behind the `MediaStore` cursor stand-in; `content://media/...` addresses are written out to `Caches/gallery` only when
  a picture or video is added), Photos access (full, limited with Apple's "select more" sheet, refused opens Settings), the share
  sheet, saving to Photos (add-only), a background task while an export runs, and Text to Speech (AVSpeechSynthesizer).
- **Pickers in shared code.** The `ActivityResultContracts` stand-ins are asynchronous now and go through `IosPick`, so every
  `rememberLauncherForActivityResult`, `rememberMediaPicker`, `rememberDocumentPicker` and `rememberVideosPicker` in the shared code
  opens the iOS picker. The editor's Media tab, "View all" and "From Files" go through `MediaPicks` like on Android.
- **Open in AbsentMotion.** Document types for `.absproj`/`.amproj` (exported type `app.absentmotion.project`), `.abmfx`
  (`app.absentmotion.effects`), XML, JSON, zip, and pictures, videos and sounds (as an alternate app). `onOpenURL` copies the file
  into `Caches/opened` and `IosAppState.openFiles` imports projects and effect packs or starts a project from media, like the desktop app.
- **Export.** The shared export screen runs on the desktop export pipeline (FFamp, VideoToolbox) and writes to `Documents/Exports`.
  A finished video, GIF or single picture is also saved to Photos; Share opens the iOS share sheet.
- **Home bar.** `HomeChrome` (shared `HomeScreen.kt`, off on Android and the computer) hides the app's own bottom bar; the SwiftUI
  `TabView` (Liquid Glass on iOS 26) has Projects, Community, Templates, Tools and Help, and a glass "+" button starts a new project.
  The one Compose view controller moves into whichever tab is shown. The bars hide while the editor, a sheet or a dialog is open.
- **Keyboard.** `IosKeys` runs the computer's shortcut list (`DeskShortcuts`) in the editor from a hardware keyboard. Compose only
  gets key presses while its input view is the first responder and something in Compose has focus: `SlotController` makes the
  input view first responder when a tab appears, and the root `Box` takes focus back whenever focus is lost (a text field closing).
- **Test hooks (debug builds only).** Lines written to `Library/Caches/AbsentMotion/hook.txt` run in the app: `open <title>`, `close`,
  `play`, `stop`, `export`, `openfile <path>`, `add <path>`, `page <n>`. An empty file `Library/Caches/AbsentMotion/audio-tap` makes
  the sound output also write `audio-tap.f32` (32-bit float stereo) so playback can be checked without hearing it; the log shows
  `AMAudio out peak` once a second while sound plays.

Simulator lesson: `xcrun simctl addmedia` with files on the external SSD makes CoreSimulatorService wait on a macOS privacy dialog
and every `simctl` call hangs; copy test media to the internal disk first.

Checked on the iPhone Air simulator (4 December): the Liquid Glass tab bar with Projects, Community, Templates, Tools and Help and
the glass "+" (it opens the new-project sheet and the bars hide while sheets and the editor are open); Photos access with "Select
Photos" (limited) and the Media tab grid showing only the picked items with "Choose More"; adding a Photos video, a HEIC photo (added
as JPEG) and a GIF (turned into a looping clip) from the grid; Apple's Photos picker with several items; the Files picker (a sound
added from On My iPhone › AbsentMotion); a linked folder kept as a bookmark; Open in AbsentMotion for an XML project and for a video
(new project sized to the video); export of H.264 video, GIF, PNG sequence and M4A with progress and Cancel, files in
Documents/Exports, video and GIF saved to Photos, the share sheet; the export check passes; sound output measured through
`audio-tap` (peak about 0.3, RMS 0.03 while the Media sample plays); Text to Speech with the device voices added as a sound layer.

Fixed while checking: videos from Photos could not be added (the iOS MediaExtractor and MediaMetadataRetriever were empty stand-ins;
they now read through FFamp like the computer app), GIFs could not be added (iOS now uses the computer's FFamp GIF-to-clip path),
export said "Not supported on this phone" (an empty codec list counted as "no encoders"), export stopped with "no iOS version yet"
(the audio FX rack, `shared/cpp/audio_fx_jni.cpp`, is now built into the engine and bridged), every still frame read back black
(`BufferedImage`'s own pixel field hid the caller's array inside `apply {}`), the Media tab did not refresh after Apple's
limited-library sheet (Photos changes are now watched), toasts were never shown on iOS.

### Still to do

- Device (`iphoneos`) builds of Skia, the engine and FFamp; sockets (Send to device), QR codes, AES-GCM, haptics.

## Stage 3: app features (4 December 2026)

- **Keyboard and pointer.** Arrow keys, Space and the other computer shortcuts work in the editor from a hardware keyboard (checked on
  the iPhone Air simulator; see Keyboard above). `UIApplicationSupportsIndirectInputEvents` is on, so a trackpad or mouse on iPad
  arrives as pointer input with buttons and the shared right-click menus can see secondary clicks (not tried yet: the iPad
  simulator was only driven through hooks and screenshots).
- **Native glass in the editor.** `NativeGlass` (shared `ChromeIcons.kt`, empty on Android and the computer) lets iOS draw the
  editor top bar's buttons (exit, back, project settings, export, link to parent, delete, layer menu) as UIKit Liquid Glass
  buttons (`UIButton.Configuration.glass()`, `.prominentGlass()` for the tablet's export). They are `UIKitView`s inside the Compose
  layout, so tutorials still find them by their Compose targets and the export screen and dialogs still cover them. The title
  field, the panels, the sheets and the menus stay Compose: a native menu needs a native button to open it and the sheets carry
  editor state, so they were left as they are.
- **Background export.** On iOS 26 an export also asks for a `BGContinuedProcessingTask` (identifier
  `app.absentmotion.ios.export.<uuid>`, registered just before it is submitted; `BGTaskSchedulerPermittedIdentifiers` and the
  `processing` background mode are in `Info.plist`). The system shows the title and percent and its stop button cancels the
  export. The GPU is asked for when `BGTaskScheduler.supportedResources` has it and the request is resent without it when that is
  refused (it needs the `com.apple.developer.background-tasks.continued-processing.gpu` entitlement, which needs a signed build);
  without the GPU the engine falls back to drawing on the CPU like after a lost GPU on the computer. The Simulator has no
  `BGTaskScheduler` ("not available on this platform"), so this needs a device; there the export still keeps the older background
  task and finished in the background in the Simulator.
- **Notifications.** The first export asks to send notifications; an export that ends while the app is in the background posts
  "Export finished" or "The export did not finish" (the Android texts). Checked in the Simulator.
- **Camera.** The Media tab's Camera opens Apple's camera (`UIImagePickerController`, photo and video with sound), asks for camera
  access first, adds the take as a layer and saves it to Photos too. The Simulator has no camera, so it only shows the no-camera
  message there.
- **Sound recording.** The Audio tab's Record uses `AVAudioRecorder` (AAC, 48 kHz mono, peak meter for the level bars) after the
  microphone permission; the session switches to play-and-record while recording and back to playback after.
- **Music library.** The Audio tab has a Songs tile (shared `MusicLibrary` slot) that asks for Apple Music access and opens
  `MPMediaPickerController`; downloaded songs without copy protection are copied out as M4A and added as sound layers. The
  Simulator has no Music library and shows nothing after access is given, so this needs a device.
- **Export result and film strips.** The export result plays the video in Apple's player (`AVPlayerViewController`, paused when the
  result closes) and GIFs through ImageIO; pictures, sequences and files use the shared previews. Video layers have their timeline
  film strips now: `ContentResolver.openFileDescriptor` opens files read-only, so the shared media version (`fileVersion`) is known.
- **Project platform.** Projects made on iOS say `amplatform="ios"`, like Alight Motion's iPhone projects (`Scene.platform`, set at
  start; Android and the computer keep "android").
- Not done here: device builds (later, on request).

## AI on iOS (4 December 2026)

Every AI part of the computer app now runs on iOS, built into `AmEngine.framework` with the engine (hidden symbols, only the JNI
names in `exports.txt` are exported):

- **Native parts** (`ios/native/CMakeLists.txt`, the same sources and options as `pc/native/CMakeLists.txt`): whisper.cpp (Accelerate,
  plus Metal on devices; the Simulator's Metal cannot map ggml's buffers, so Simulator builds use the CPU), ncnn on the CPU with the
  same layer list, rnnoise, DeepFilterNet, the motion tracker, YuNet faces, the background model (`absent_bg`), cut-out, object
  removal, RIFE's CPU warp and `pc/native/ai_desktop.cpp`; the macOS Vision files `faces.mm` and `subjects.mm` work unchanged on iOS
  (Vision faces run on the CPU in the Simulator). They compile into the `AmAi` object library, so `cmake --build <out> --target AmAi`
  checks the device build without Skia.
- **Bridge**: `jni_bridge.py` writes one `*Jni` object per JNI file (`WhisperJni`, `NoiseReductionJni`, `AiNativeJni`, `DeskAiNativeJni`,
  `BackgroundRemovalJni`, `FaceDetectorJni`, `MotionTrackerJni`); `ios/build.gradle.kts` points the shared and desktop `external fun`s
  at them. The JNI stand-in gained `ThrowNew` (rethrown in Kotlin after the call), UTF-8 strings for `GetStringUTFChars` and int
  callbacks for `CallVoidMethod` (caption progress).
- **Kotlin**: iOS uses the computer's AI code (`DeskAiNative`, `DeskFaces`, `DeskSubjects`, `DeskReverse`, `DeskVideoMatte`,
  `DeskAiVideo`, `DeskClipSmooth`); `PlatformFeatures.desktopAi` (true on the computer and iOS) picks those paths in shared code.
  The background model ships in the app (`assets/absent_bg.abg`); captions, noise, Enhance, Smooth and object removal models
  download from the same places as on the other platforms.
- **Test hooks**: `ai <tool> [layer] [option]` in `hook.txt` runs a tool through the same code as the buttons: `captions`, `fx` (every
  audio effect against the dry mix), `faces`, `track [layer] [x y]`, and the AI tools by name (`background`, `noise`, `enhance [layer]
  [upscale2|upscale4|sharpen|faces]`, `remove [layer] [x y]` with x and y as fractions, `video`, `smooth [layer] [ai|flow|blend]`,
  `reverse`); `fps <n>` sets the project frame rate.

Checked on the iPhone 18 Pro simulator (debug build, CPU): Auto Captions (small model, 264 MB in 6.6 s) wrote 10 correct captions for
10.4 s of speech in 3.5 s (3.0x real time); all 12 audio effects change the mix; Reduce Noise lowered the noise floor by 15 dB (9.6 s
clip in 1.6 s); Remove Background on a photo in 0.6 s; face tracking found the face in 71 ms and followed it through 120 frames in
3.9 s; motion tracking followed 120 frames in 2.1 s; Enhance Faces (Vision + Real-ESRGAN) in 1.2 s; Enhance 2x 640x426 to
1280x852 in 12.3 s; object removal in 3.2 s; video background removal of 120 frames in 15.5 s; Reverse in 1.0 s; AI Smooth (RIFE)
12 to 36 fps, 144 frames in 73 s. Vision's subject masks do not run in the Simulator, so object removal there picks the subject from
the background model instead (the computer's fallback). The device build of the AI parts compiles and links (Metal on); not run on a
device yet.

## Device build (4 December 2026)

Building for iPhone and iPad (`iphoneos`, arm64, iOS 17 or newer):

1. Skia for devices: the Simulator's `args.gn` with `ios_use_simulator = false`, plus
   `extra_cflags = [ "-ffile-prefix-map=<Skia folder as the out folder sees it>=skia" ]` (and the same for `extra_asmflags`) so no
   folder of the build machine ends up in the app. `bin/gn gen <out>`, then the same `ninja -C <out> -j4 ...` line as for the Simulator.
2. `AM_SKIA_LIBS=<device Skia out> ios/build.sh iphoneos Release` builds FFamp, the engine and the AI parts (whisper.cpp on Metal on
   devices), the Kotlin framework (release), and the app. `ios/native/CMakeLists.txt` maps the repository and every `third_party`
   folder (followed through links) to relative names, so build paths stay out of the binaries.
3. Without signing set up, `build.sh` builds unsigned and also writes `ios/build/ipa/Payload/AbsentMotion.app` (debug symbols
   stripped) and `ios/build/AbsentMotion.ipa`. With `ios/App/Signing.xcconfig` present it signs with that team instead
   (`-allowProvisioningUpdates`); `AM_UNSIGNED=1` forces the unsigned build.

First device build (4 December): `AbsentMotion.ipa` 82 MB, the app 199 MB (Kotlin framework 67 MB, engine with FFamp and the AI
parts 26 MB, whisper.cpp with Metal), arm64, iOS 17; unsigned; not run on a device yet. The privacy scan of the `.ipa` (strings of
every binary, every text file) found no build-machine folders, user or machine names or team IDs; the only addresses are third-party
credits (font designers, FreeType) and the project's public GitHub links in the help pages.

Signing: `ios/App/AbsentMotion.xcconfig` (in git) turns on automatic signing and includes `ios/App/Signing.xcconfig` if it exists.
`Signing.xcconfig` is git-ignored and holds one line, `DEVELOPMENT_TEAM = <team ID>`. Never choose a team in Xcode's Signing &
Capabilities tab: that writes the team into the project file. Unsigned command-line builds pass `CODE_SIGNING_ALLOWED=NO`.

### Installing on the iPad

Signed by Xcode with the separate AbsentMotion Apple ID (never a personal Apple ID):

1. Connect the iPad with a USB-C cable, unlock it and tap **Trust** on "Trust This Computer?", then enter the iPad passcode.
2. In Xcode open **Window › Devices and Simulators** and wait until the iPad is ready (the first time Xcode copies debug support).
3. On the iPad: **Settings › Privacy & Security › Developer Mode** › on, restart, and tap **Turn On** after the restart. (The switch
   shows up once the iPad has been connected to Xcode.)
4. In Xcode: **Settings › Accounts › + › Apple Account**, sign in with the AbsentMotion Apple ID. Select it, **Manage Certificates
   › + › Apple Development**.
5. Find the team ID: in Terminal, `security find-certificate -a -c "Apple Development" -p | openssl x509 -noout -subject` prints
   `OU=<team ID>` for the certificate just made (check that its `CN` names the AbsentMotion account); it is also under Membership
   details at developer.apple.com/account when signed in with that account.
6. Create `ios/App/Signing.xcconfig` with the single line `DEVELOPMENT_TEAM = <team ID>`.
7. Build: `AM_SKIA_LIBS=<device Skia out folder> ios/build.sh iphoneos Release`. The first signed build creates the
   provisioning profile. If Xcode says the bundle ID is not available, the free team cannot use `app.absentmotion.ios`; ask before
   changing it.
8. `xcrun devicectl list devices` shows the iPad's identifier. Install with
   `xcrun devicectl device install app --device <identifier> ios/build/DerivedData/Build/Products/Release-iphoneos/AbsentMotion.app`.
   Or open `ios/App/AbsentMotion.xcodeproj`, set **Product › Scheme › Edit Scheme › Run › Build Configuration** to Release (only the
   release Kotlin framework is built for devices), pick the iPad and press **Run**.
9. On the iPad the first time: **Settings › General › VPN & Device Management**, tap the AbsentMotion developer and **Trust**.
   Apps signed by a free team stop opening after 7 days; build and install again.

With SideStore or AltStore and the unsigned `.ipa` (they sign it with the Apple ID given to them, again the AbsentMotion one):

- Developer Mode must be on (steps 1 to 3).
- **AltStore**: install AltServer on the Mac, install AltStore on the iPad from it with the cable, then in AltStore **My Apps › +**
  and pick `AbsentMotion.ipa` (copied to the iPad with AirDrop or the Files app). AltStore refreshes the 7-day signature while
  AltServer can reach the iPad.
- **SideStore**: once SideStore is installed (pairing file and its VPN app, see sidestore.io), **My Apps › +** and pick the `.ipa`.
- Free Apple IDs allow 3 sideloaded apps at a time.

## 5.5 features on iOS (4 December 2026)

r55 merged into ios60 (drawing top row, brush library and importers, signed custom tools, Turbulent Displace and Warp Blur,
no-GPL codecs). The shared code compiled on iOS after a handful of stand-ins; the rest is the parts below.

- **Custom tools.** `tool_core.c`, `tool_wasm.c` and the QuickJS amalgamation are built into `AmEngine.framework` (interpreters
  only, no JIT) and `tool_run` is exported. `ToolJs`'s `external fun nativeRun` is pointed at `ToolJsNative`
  (`ios/src/standins/kotlin/app/absentmotion/tools/custom`), a cinterop bridge to `tool_core.h` in place of `tool_jni.c`: the
  `ToolHost` callbacks are `staticCFunction`s that call the Kotlin host, and the tool thread gets its 16 MB stack. The Ed25519
  check runs on a `java.math.BigInteger` stand-in with SHA-512 from CommonCrypto; Base64, org.json and the zip reader were already
  there. Tool haptics need nothing: Compose's iOS `HapticFeedback` already uses UIKit's feedback generators.
- **Developer build.** `-PtoolVerificationOff=true` makes `BuildConfig.TOOL_VERIFY_OFF` true for Simulator debug builds (warning at
  start, Add from file in Home › Tools); Gradle refuses it for Release and device tasks.
- **Tool downloads.** `Socket` + `SSLSocketFactory` stand-ins open a Network.framework TLS connection to the address the tool code
  resolved, with the tool's host as the TLS server name. Checked: a public site loads, an expired certificate (-9814) and a wrong
  host (-9808) are refused. `NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT` must not be used from Kotlin/Native (it crashed a send).
- **Drawing.** The top row (undo, redo, eyedropper, layers, mask brush, cut selection) and the taller sliding panel work as they
  are. Compose reports no pressure for finger touches on iOS, so Stylus pressure mode drew hairlines; a missing pressure now
  counts as full (`touchPressure`, patched into `DrawingEditor` at build time). Apple Pencil pressure is not read yet.
- **Brushes.** The brush library and every importer are shared code. Two stand-in bugs broke imports: `Inflater.reset` kept zlib's
  pending input, so the second deflated entry of any zip failed and imported brushes showed as damaged; and zip dates before 1980
  wrapped to 2098. The library now sits below the status bar (system bar padding, on Android too).
- **Codecs.** The desktop encoder list runs unchanged: H.264 tries `h264_videotoolbox`, then FFamp's own `h264_ffamp`; HEVC is
  `hevc_videotoolbox` only. FFamp's apache55 branch builds for iOS with no x264, x265 or Xvid.
- **Version.** The app says 5.5.0; `-PamVersionName=5.5.0 -PamVersionCode=68` sets the iOS `BuildConfig` until `version.properties`
  moves (the example tools need version 68).
- **Hooks** (debug): `brushes`, `verify <amtool>`, `http <url>`, `software on|off`, `encoders`.

Checked on the iPhone Air simulator: the signed Text Physics package added through Add from file in a developer build ("Signed by
AbsentMotion"), its Physics button in the layer tools dropping a text layer with bounce and spin keyframes (QuickJS plus its
WebAssembly module); a changed copy of the package fails the signature; drawing with the new top row, the eyedropper picking a
colour from the picture, the layers list; a GIMP brush imported through the Files picker and drawn with; H.264 export through
VideoToolbox, and through `h264_ffamp` with hardware encoders refused.

Device build with these features (4 December 2026): `AbsentMotion.ipa` 87 MB, the app 202 MB, 5.5.0 (68), arm64, iOS 17, unsigned,
tool verification on (`TOOL_VERIFY_OFF = false`). The version was passed as `ORG_GRADLE_PROJECT_amVersionName=5.5.0
ORG_GRADLE_PROJECT_amVersionCode=68` to `ios/build.sh iphoneos Release`. The privacy scan found no build-machine folders, user or
machine names, team IDs or provisioning; the addresses are the third-party credits in the licences file, as before. Not run on a
device yet.
