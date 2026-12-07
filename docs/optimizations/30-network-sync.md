# Network, WebDAV, downloads, updates and sync — optimization audit

Read-only inspection of the shipping network paths. Each entry names the exact code location, the concrete cost, and a targeted change. Line numbers refer to the repository state at audit time.

## HTTP transport and cache

### 1. Stop disconnecting every HTTP response; it defeats keep-alive
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateSource.kt:93-95`

**Problem:** `TrustedHttp.get()` calls `connection.disconnect()` in `finally` after every request, including successful fully-read responses. `disconnect()` tells `HttpURLConnection` that reuse is unlikely and closes the idle socket, so the next request to the same host pays a new TCP/TLS setup. The update flow makes several sequential requests to GitHub (release list, sums/manifest/signature, APK), and community thumbnails make many requests to the same host.

**Fix:** On the success path, consume/close the response stream and return without calling `disconnect()`. Call `disconnect()` only for redirects, aborts, and error paths. Alternatively migrate the call sites to one shared client (see point 2) and use its connection pool.

**Impact:** Removes one TCP+TLS handshake (typically 1-3 RTTs) from every additional request to a host; on mobile this is roughly 0.3-1 s per request and avoids extra radio wake-ups.

**Effort:** Low (1-2 h).

### 2. Reuse one HTTP client for bursty thumbnail and feed requests
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateSource.kt:75`

**Problem:** Every `get()` builds a fresh `HttpURLConnection` via `target.toURL().openConnection()`, and `CommunityClient.effectPictures()` creates a new `TrustedHttp` per worker. A single effect pack can issue up to 2N requests with 24 workers, each doing DNS lookup and TLS setup, with no per-host concurrency limit.

**Fix:** Introduce a process-wide HTTP client (OkHttp with a shared `ConnectionPool` and `Dispatcher`, or a small wrapper around a persistent `HttpURLConnection` per host) and pass it through `CommunityClient`/`TrustedHttp`. Cap concurrent requests per host (4-6) and coalesce identical in-flight URLs.

**Impact:** Cuts TLS handshakes from one per thumbnail to one per host per session; a 20-content pack drops from 40 TLS setups to a handful and avoids saturating the radio.

**Effort:** Medium (1-2 days).

### 3. Give `HttpCache` a freshness window instead of revalidating on every access
**File:** `shared/kotlin/app/absentmotion/ui/home/HttpCache.kt:14-18`

**Problem:** Any cached entry with an ETag immediately issues an `If-None-Match` request. The update check, community index and pack-update check therefore each perform a network round-trip on every process start/tab open even when the cached body is seconds old.

**Fix:** Persist the fetch timestamp, and serve the cached body without network when it is inside a per-call `maxAge` (for example 30 min for the community index, 6 h for the release list). Use `Cache-Control: max-age` when present and fall back to the configured TTL.

**Impact:** Removes one conditional request per cold start and per community open; saves 1 RTT and a radio wake-up each time.

**Effort:** Low (2-4 h).

### 4. Write cache bodies atomically so a crash cannot pair a truncated body with a valid ETag
**File:** `shared/kotlin/app/absentmotion/ui/home/HttpCache.kt:24-27`

**Problem:** A 200 response writes `body.writeBytes(bytes)` and only afterwards writes the new ETag. If the process dies or storage fills during the body write, the old ETag file can remain next to a truncated body. The next launch sends the old validator, receives 304, and returns corrupt JSON (release list, community index or packs).

**Fix:** Write the body to `<key>.body.part`, `fsync`/close it, rename it over the body, then write the ETag via a temporary file + rename. Treat any body/validator pair as valid only when both renames completed.

**Impact:** Eliminates a class of persistent parse failures that currently require clearing app cache; avoids repeated failed update/community loads.

**Effort:** Low (2-3 h).

### 5. Support `Last-Modified` as a cache validator, not only ETag
**File:** `shared/kotlin/app/absentmotion/ui/home/HttpCache.kt:14-15`

**Problem:** The cache stores only `ETag`. Servers/CDNs that provide `Last-Modified` but no ETag are never revalidated and always re-download the full body.

**Fix:** Store either validator (prefer ETag, fall back to Last-Modified) and send `If-None-Match` or `If-Modified-Since`. On 304, refresh the stored timestamp. On 200, update whichever validator is present.

**Impact:** Turns repeated full downloads into 304s for Last-Modified-only hosts; meaningful for the community index and readme-style content.

**Effort:** Low (2-3 h).

### 6. Include `cacheDir/http` in the storage sweep
**File:** `shared/kotlin/app/absentmotion/library/StorageSweep.kt:63-72`

**Problem:** `sweepStorage` cleans projects, templates, media and AI/GIF folders, but the HTTP cache lives in `cacheDir/http` (release list, community index, packs) and is never pruned. Old entries and abandoned `.body`/`.etag` pairs accumulate for the lifetime of the install.

**Fix:** In `sweepStorageDaily`, delete cache entries older than a fixed age (for example 14 days) and remove orphaned body/etag/part files. Keep the current index/packs entries if their timestamps are fresh.

**Impact:** Bounds cache growth and makes cache scans cheaper; prevents multi-MB stale community indexes from surviving indefinitely.

**Effort:** Low (1-2 h).

### 7. Precompile the checksum-line regex in `parseSums`
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateSource.kt:109-114`

**Problem:** `Regex("^([0-9a-fA-F]{64}) [ *]?(.+)$")` is constructed inside `mapNotNull` for every line of `SHA256SUMS.txt`. A typical file has hundreds of lines, so each APK download compiles hundreds of identical regex objects.

**Fix:** Hoist the regex to a top-level `private val SumsLine = Regex(...)` and reuse it. Compare `groupValues[2]` without the extra set allocation (return the single match directly).

**Impact:** Removes hundreds of regex compilations and temporary objects per checksum verification; measurable on low-end devices and repeated retries.

**Effort:** Low (15 min).

## Update checks

### 8. Throttle automatic update checks across process starts
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateCheck.kt:85-89`

**Problem:** `checkedAtStart` is process-local, so `Updates.atStart()` calls `fetchLatest()` on every app launch (cold start, activity recreation after process death, desktop start). Nothing persists the last successful check time.

**Fix:** Store `lastUpdateCheck` in settings and skip the automatic check when it is younger than a configurable interval (6-24 h). Manual checks bypass the throttle. Record the timestamp only after a successful fetch, and optionally back off on failure.

**Impact:** Eliminates one GitHub API request per launch; for 20 launches/day this removes ~20 release-list requests and their radio wake-ups.

**Effort:** Low (1-2 h).

### 9. Single-flight automatic and manual update checks
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateCheck.kt:96-110`

**Problem:** `checking` is set only for manual checks. An automatic check can be in flight when the user taps "check", and `check()` starts a second `fetchLatest()` because only `manual && checking` is guarded. Both requests parse and may race to overwrite `answer`/`settings.newestVersion`.

**Fix:** Keep one shared `Job?` (or `Mutex`) for the whole check. If a check is already running, return or await the same deferred result; mark `checking` for automatic checks too.

**Impact:** Prevents duplicate release-list requests and duplicate state writes during the exact moment users are most likely to tap the button.

**Effort:** Low (1 h).

### 10. Use a realistic update-check timeout and one retry
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateCheck.kt:120-125`

**Problem:** Automatic and manual checks use 5 s for both connect and read (`TIMEOUT_MS`). On a slow mobile network the GitHub response can exceed 5 s, the exception is swallowed (`Log.i`), and the user sees "Failed"/no update until the next launch. There is no retry.

**Fix:** Use 10-15 s read timeout, keep a shorter connect timeout, and retry once on timeout/5xx with a small jitter. If the cached release list exists, fall back to it rather than reporting failure.

**Impact:** Converts transient slow-network failures into successful checks without materially delaying the common fast path.

**Effort:** Low (1 h).

## WebDAV and backup upload

### 11. Do not send Basic credentials over plain `http://` WebDAV URLs
**File:** `shared/kotlin/app/absentmotion/library/WebDav.kt:13,22-25`

**Problem:** The only scheme validation accepts both `http://` and `https://`, and then sends `Authorization: Basic <base64(user:password)>` preemptively. A user who pastes an `http://` URL exposes the password and the entire backup to any network observer.

**Fix:** Require `https://` by default; allow `http://` only for loopback/private test servers behind an explicit opt-in. If cleartext is allowed, skip the `Authorization` header and surface a warning instead of silently leaking it.

**Impact:** Removes a credential and backup-confidentiality exposure without changing normal HTTPS uploads.

**Effort:** Low (1 h).

### 12. Stream the backup ZIP into the PUT instead of staging a full temp file
**File:** `shared/kotlin/app/absentmotion/ui/home/BackupUi.kt:116-127`

**Problem:** WebDAV backup first computes total source bytes, checks free space for the whole archive, writes the complete ZIP to `cacheDir`, then reads that temp file again in `WebDav.upload()` and deletes it. A 1 GB backup performs an extra 2 GB of disk I/O and requires 1 GB of temp space.

**Fix:** Add a streaming upload that writes the ZIP directly to the HTTP output stream using `setChunkedStreamingMode` (or a sized stream if the ZIP size can be computed), with the same `Backup.write()` progress callback wired into upload progress. Keep the temp-file path only as a fallback when the server rejects chunked PUTs.

**Impact:** Halves backup disk I/O and removes the temp-space requirement; weekly backups finish faster and are less likely to fail on low-storage devices.

**Effort:** Medium (1-2 days).

### 13. Use a large transfer buffer for WebDAV PUT
**File:** `shared/kotlin/app/absentmotion/library/WebDav.kt:26-27`

**Problem:** `file.inputStream().copyTo(output)` uses Kotlin's default 8 KB buffer. A 1 GB upload issues ~131k write calls to the socket stream, adding syscall and JNI overhead.

**Fix:** Copy with an explicit 128-256 KB buffer, or use `FileChannel.transferTo()` on desktop and a 128 KB buffered stream on Android. Keep the fixed-length streaming mode.

**Impact:** Fewer write syscalls and better throughput on fast Wi-Fi/LAN; especially visible on desktop WebDAV and NAS targets.

**Effort:** Low (30 min).

### 14. Use an idle timeout instead of a size-scaled read timeout for WebDAV
**File:** `shared/kotlin/app/absentmotion/library/WebDav.kt:19-20`

**Problem:** `readTimeout` is computed as `120000 + file.length()/5000` ms. Because `readTimeout` is a per-read idle timeout, a stalled server can hang the upload for ~200 s on a 400 MB backup and much longer on multi-GB backups before the failure is reported. The formula does not make slow-but-alive connections more reliable.

**Fix:** Use a fixed idle timeout (30-60 s) and rely on per-read semantics for slow links. If long uploads need protection, add a total deadline and retry/resume logic rather than inflating the idle timeout.

**Impact:** Detects dead connections in under a minute instead of minutes; the user can retry or switch networks sooner.

**Effort:** Low (30 min).

### 15. Validate WebDAV auth/path before streaming the archive
**File:** `shared/kotlin/app/absentmotion/library/WebDav.kt:17-28`

**Problem:** The code opens the target URL, sets `doOutput`, and starts writing the fixed-length body immediately. If the URL is wrong, the folder is missing, or credentials are rejected, the server may read or discard a large body before the client sees 401/403/404.

**Fix:** Issue a small `OPTIONS` or `PROPFIND` (Depth: 0) against the target folder first and fail fast on non-2xx. Alternatively send `Expect: 100-continue` and wait for the interim response before opening the file stream, if the HTTP stack supports it.

**Impact:** Avoids uploading an entire multi-GB backup just to discover a typo or expired password.

**Effort:** Low-Medium (2-4 h).

### 16. Avoid reading every large media file twice when building the backup ZIP
**File:** `shared/kotlin/app/absentmotion/library/Backup.kt:62-63,355-367`

**Problem:** Every non-XML entry uses `storedEntry()`, which drains the whole file once to compute CRC/size and then rewinds the `FileInputStream` so `ZipOutputStream` can read it again. For files above the 4 MB in-memory threshold (most photos and videos), a 5 GB backup reads 5 GB extra from disk before writing anything.

**Fix:** For large entries, use a DEFLATED entry (or a data-descriptor flow) so CRC/size are produced during the single write pass. If STORED is required for media, persist size/CRC in the backup index or compute them while copying through a temp file, not by re-reading the source.

**Impact:** Removes one full read of all media from every backup; on flash storage this cuts backup preparation time and battery use substantially.

**Effort:** Medium (4-8 h).

## Update downloads and install

### 17. Resolve the APK checksum once, outside the retry loop
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateDownload.kt:310-317`

**Problem:** `val sha = checksumFor(client, apk)` sits inside the `patiently { ... }` attempt. For releases without an asset `digest`, every retry re-downloads and re-parses `SHA256SUMS.txt` (and on desktop, the manifest and signature) before resuming the APK.

**Fix:** Resolve and validate the checksum before entering `patiently`, then pass the immutable `sha256` into the retry body. On desktop, do the same with `signedChecksum()` (currently also called inside the retry in `DeskUpdater.kt:105-107`).

**Impact:** Saves one or two extra HTTPS requests per retry; on a flaky connection with three retries that is 3-6 unnecessary round-trips.

**Effort:** Low (1 h).

### 18. Persist the partial-file digest instead of rehashing it on every resume
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateDownload.kt:183-187`

**Problem:** When resuming, `receive()` opens the existing `.part` through `DigestInputStream` and drains it to rebuild the SHA-256 state before appending. A 100 MB APK that reconnects at 90 MB re-reads and hashes 90 MB before the first new byte arrives. This happens on every retry.

**Fix:** Keep a sidecar metadata file (`offset`, rolling SHA-256 state or an intermediate digest) updated after each flushed chunk, and restore that state on resume. Validate the final digest as today. If persisting hash state is too complex, at least record a verified prefix digest per 8-16 MB block so only the tail is rehashed.

**Impact:** Removes hundreds of milliseconds to seconds of read+hash work per reconnect and avoids extra flash reads on large APKs.

**Effort:** Medium (1 day).

### 19. Send `If-Range` when resuming an APK download
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateDownload.kt:161-167`

**Problem:** Resume sends only `Range: bytes=N-`. If the asset at that URL was replaced between attempts, the server can return a 206 for the new file starting at N, and the client appends new-file bytes to old-file bytes. The SHA-256 check catches it only after downloading the rest of the file.

**Fix:** Capture `ETag`/`Last-Modified` from the first 200 response and persist it alongside the partial file. Send `If-Range: <validator>` on resume; if the server returns 200 instead of 206, discard the partial and restart cleanly.

**Impact:** Prevents wasted downloads and a confusing checksum failure when a release is re-uploaded mid-download; also avoids mixing builds.

**Effort:** Low (2-3 h).

### 20. Make the download retry policy survive long outages and honor `Retry-After`
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateDownload.kt:220-249`

**Problem:** Retries stop after eight attempts or after three consecutive attempts with no byte progress, using fixed waits of 2 s, 5 s and 10 s. A network handoff or a 30 s tunnel can therefore permanently kill a nearly complete APK. The 429/503 paths are classified as transient but `Retry-After` is ignored.

**Fix:** Use exponential backoff with jitter up to 60 s, allow more no-progress attempts (for example 6-10), reset the stall counter on any progress, and parse `Retry-After` for 429/503. Pause and resume on `ConnectivityManager` network callbacks instead of failing while offline.

**Impact:** Large downloads survive subway/tunnel/Wi-Fi-to-cellular transitions instead of restarting from scratch on the next user action.

**Effort:** Medium (4-8 h).

### 21. Stop rehashing the entire APK on every launch when restoring an update
**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateDownload.kt:352-356`

**Problem:** `cachedApkReady()` calls `sha256Of(files.apk)` every time `Updater.atLaunch()` finds a resume record. With a 100-400 MB APK this is a full-file read+hash on the startup path, competing with app initialization and UI work.

**Fix:** Persist a verification record (size, last-modified, SHA-256, release stamp) when the file is first verified, and trust it if size/mtime/stamp are unchanged. Rehash only when the record is missing or the file metadata changed. The install session still computes the digest while copying, so this is not the last line of defense.

**Impact:** Removes a multi-hundred-millisecond to multi-second startup stall when an update is pending; avoids a large flash read at launch.

**Effort:** Low (2-4 h).

### 22. Throttle update progress notifications and reuse the number formatter
**File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:81-108`

**Problem:** The progress coroutine wakes every 500 ms and, whenever `done` changed, builds a new `Notification`; `progressNotification()` calls `updateMegabytes()` twice, and each call creates a new `NumberFormat`. A long download causes hundreds of notification rebuilds and formatter allocations on the main-thread service scope.

**Fix:** Update at most once per second or per 5% / 5 MB step, cache a single `NumberFormat` per service/locale, and build the notification only when the displayed text or percent actually changes. Use `setProgress` with `setOnlyAlertOnce` as today.

**Impact:** Cuts notification churn by 2-10x during large downloads, reducing battery use and UI-thread work in the app process.

**Effort:** Low (1-2 h).

## Community feed, assets and sync helpers

### 23. Resume interrupted community asset downloads
**File:** `shared/kotlin/app/absentmotion/library/Community.kt:516-518`

**Problem:** `fetch()` unconditionally deletes the `.part` file before opening the connection. A 20 MB bundle or effect pack that fails at 90% restarts from byte 0 on retry; on mobile data this can repeatedly consume the full file size.

**Fix:** Keep the `.part` between attempts, send `Range: bytes=<part.length()-` plus `If-Range` using a stored ETag, and accept 206 only when `Content-Range` starts at the expected offset. On a 200 response, truncate and restart. Clean up `.part` only after a permanent failure or verification failure.

**Impact:** Saves up to the full asset size per retry; especially important for the 20 MB bundle limit and metered connections.

**Effort:** Medium (4-8 h).

### 24. Avoid rehashing already-verified cached assets on every use
**File:** `shared/kotlin/app/absentmotion/library/Community.kt:509-515`

**Problem:** Every `download()` call on an existing target computes `sha256Of(target)` over the whole file before returning it. For effects/brushes/tools the filename already contains the SHA-256; for bundles/presets the file can be tens of MB. Repeated imports of the same item re-read the file each time.

**Fix:** Store a verification stamp (size, mtime, sha) in a sidecar or a small in-memory map keyed by canonical path, and trust it while size/mtime are unchanged. Hash only on first download or when the stamp is absent/mismatched.

**Impact:** Removes a full asset read from every repeat import; makes reopening a downloaded pack near-instant.

**Effort:** Low (2-4 h).

### 25. Fetch effect heroes lazily instead of downloading both images for every content
**File:** `shared/kotlin/app/absentmotion/library/Community.kt:416-428`

**Problem:** `effectPictures()` downloads a thumbnail and a hero for every content entry in an effect pack, using up to 24 worker threads. For N contents this is up to 2N requests even though the grid/list usually only needs the thumbnail. The hero image is often an order of magnitude larger.

**Fix:** Fetch thumbnails first (limited to 4-6 concurrent requests), and fetch the hero only when the detail sheet opens or the item is selected. Reuse one HTTP client and skip already-cached images before scheduling work.

**Impact:** Roughly halves the number of image requests and bytes for opening an effect pack; reduces peak memory and radio time.

**Effort:** Medium (4-8 h).

### 26. Bound and deduplicate grid thumbnail loads
**File:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:692-719`

**Problem:** Each visible grid card launches its own `LaunchedEffect` that calls `client.thumbnail()`, `effectPicture()` or even `renderedEffectPictures()` with no global concurrency limit or in-flight dedupe. Scrolling a large grid can start dozens of simultaneous requests; effect cards without thumbnails can trigger a full package download and render per card.

**Fix:** Route thumbnail work through a shared limited dispatcher/semaphore (4-6 permits), deduplicate by `thumbKey`, and make expensive effect-package rendering an explicit on-open action rather than an eager grid side effect. Cancel queued work when the card leaves the viewport.

**Impact:** Prevents request storms and multi-MB package downloads while scrolling; keeps the grid responsive on slow networks.

**Effort:** Medium (1 day).

### 27. Retry only transient thumbnail failures
**File:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:1189-1197`

**Problem:** `withRetries(3, 2000)` retries every `Result.failure`, including 404/410, malformed content and permanent validation failures, with 2 s and 4 s sleeps. A permanently missing thumbnail keeps a shimmer for ~6 s and makes two extra requests.

**Fix:** Retry only `IOException`/5xx/429/timeouts; fail fast on 4xx, `CommunityItemUnavailable`, invalid bytes and decoding errors. Add jitter and cap total retry time.

**Impact:** Removes up to two wasted requests and ~6 s of placeholder time per permanently bad asset.

**Effort:** Low (1 h).

### 28. Keep stale download counts instead of caching an empty map for an hour
**File:** `shared/kotlin/app/absentmotion/library/Community.kt:159-172`

**Problem:** When `fetch()` throws, `counts` becomes `emptyMap()` and that empty result is stored as a successful entry with a full one-hour TTL. One transient failure therefore hides all download badges until the TTL expires.

**Fix:** On failure, keep the previous entry, or store a short negative-cache TTL (1-5 min) separately from successful data. Only replace the cached map on a successful parse.

**Impact:** Download badges survive network blips and recover within minutes instead of an hour.

**Effort:** Low (1 h).

### 29. Share one parsed community index between pack updates and the community tab
**File:** `shared/kotlin/app/absentmotion/library/PackUpdates.kt:38-47`

**Problem:** `PackUpdates.check()` first fetches `packs.json`, then constructs another `CommunityClient` and calls `index()`, which revalidates and re-parses `index.json`. At launch the community tab may independently fetch the same `index.json` again. A single launch can therefore issue multiple conditional index requests and parse the same multi-MB JSON more than once.

**Fix:** Introduce a small process-wide index holder (URL + ETag + parsed `CommunityIndex`) that both `PackUpdates` and `CommunityTab` use, and let the pack check consume the already-parsed index. Invalidate it on explicit refresh or after the cache TTL.

**Impact:** Removes one index request and one JSON parse from the startup path; saves an RTT and several MB of allocation.

**Effort:** Medium (4-8 h).

## Device-to-device sync

### 30. Reuse the AES/GCM cipher and stop flushing on every 64 KB frame
**File:** `shared/kotlin/app/absentmotion/library/DeviceLink.kt:155-163`

**Problem:** Every `send()` frame (64 KB) calls `Cipher.getInstance("AES/GCM/NoPadding")`, initializes it, encrypts, writes the frame and calls `output.flush()`. A 100 MB project produces ~1600 cipher instantiations and ~1600 flushes, forcing many small writes through the socket and defeating the `BufferedOutputStream`.

**Fix:** Keep one `Cipher` per direction and re-init it with the next nonce (or use larger 256 KB-1 MB frames). Flush only at meaningful boundaries (control frames, end of transfer, every few MB), relying on the buffered stream for data frames.

**Impact:** Cuts cipher setup and syscall count by 4-16x, improving LAN sync throughput and reducing CPU/battery during large project transfers.

**Effort:** Low-Medium (2-4 h).

### 31. Use structured concurrency when racing LAN connection attempts
**File:** `shared/kotlin/app/absentmotion/library/DeviceLink.kt:301-317`

**Problem:** `linkConnect()` launches one `CoroutineScope(Dispatchers.IO)` job per candidate host outside the caller's scope. If the scan is cancelled or the first address wins, the losing sockets continue connecting for up to `connectMs` (3 s) and are not closed until their attempt completes. With up to 8 hosts this leaves up to 8 sockets and jobs behind per cancelled scan.

**Fix:** Wrap the race in `coroutineScope`/`supervisorScope` with `async` per address, select the first successful socket, and close all losing sockets in `finally`. Cancellation then propagates and closes partial connections immediately.

**Impact:** Prevents leaked sockets/jobs and radio work after a cancelled or failed scan; makes repeated scan attempts cleaner.

**Effort:** Low-Medium (2-4 h).

## Other download paths

### 32. Add retry/resume to AI model downloads
**File:** `shared/kotlin/app/absentmotion/ai/AiModels.kt:153-174`

**Problem:** `fetch()` performs one connection with a 30 s read timeout and no retry. A single timeout aborts the whole model install; the largest model (`big-lama.bin`) is ~102 MB, and the part file is already written with append support but is never retried.

**Fix:** Wrap the request in a retry loop that re-reads `.part`, validates `Content-Range` start, sends `If-Range`, and resumes with exponential backoff (3-6 attempts). Keep cancellation cooperative via the existing disconnect job.

**Impact:** A brief network stall no longer forces a multi-hundred-MB re-download; model installs succeed on flaky connections.

**Effort:** Medium (4-8 h).

### 33. Resume linked-media downloads instead of deleting the partial on failure
**File:** `shared/kotlin/app/absentmotion/ui/editor/MediaInbox.kt:91-111`

**Problem:** `fetchMedia()` creates a `.part`, and its `finally` always deletes it. With `MaxLinkedMediaBytes` at 512 MB, an interrupted video download from a pasted link restarts from zero every time.

**Fix:** Keep the `.part` keyed by the URL hash across attempts, send `Range`/`If-Range`, and only delete on a 416/permanent mismatch or after successful rename. Reuse the same pattern as the APK downloader.

**Impact:** Saves up to hundreds of MB per retry for large linked videos; makes retry after a dropped connection practical.

**Effort:** Medium (4-8 h).

### 34. Download missing Google fonts in parallel, not serially
**File:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:333-337`

**Problem:** `fetchMissing()` calls `resolve(download = true)` for each missing font in a `filter`, and `resolve()` performs a CSS request plus a font-file request while holding a per-font mutex. A scene that references several missing Google Fonts waits for each full CSS+font chain before starting the next.

**Fix:** Collect the missing font names first, then resolve them through a limited parallel map (3-4 concurrent downloads), with one shared CSS lookup per family/weight/italic combination and a disk cache for the CSS response. Keep the existing failure backoff.

**Impact:** Cuts cold-start font hydration from N serial round-trips to roughly ceil(N/4); a scene with four missing fonts saves several RTTs.

**Effort:** Low-Medium (3-6 h).

### 35. Cache and bound downloader thumbnails
**File:** `shared/kotlin/app/absentmotion/tools/VideoDownloader.kt:306-326`

**Problem:** `thumbnail()` tries up to four candidate URLs sequentially, reads up to 8 MB per candidate, decodes the full image before downsampling, and never caches the result. Re-checking the same link re-downloads and re-decodes the same image; a URL that returns a large or non-image body can waste up to 32 MB.

**Fix:** Cache thumbnails on disk keyed by URL hash + mtime, stop after the first decoded image, validate `Content-Type`/magic bytes, cap each candidate to a smaller limit (for example 2 MB), and decode with `inJustDecodeBounds` before allocating the full bitmap. Reuse the existing downloader metadata cache directory.

**Impact:** Avoids repeated multi-MB downloads for unchanged links and reduces peak memory during link checks.

**Effort:** Low-Medium (3-6 h).
