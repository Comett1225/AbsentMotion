# 53 — Android services, notifications and foreground work

Read-only performance audit of `ExportService`, `UpdateService`, their notification call sites and the update/notification UI paths. All findings were verified in the current tree; line numbers are from the current sources.

---

### 1. Six-hour export wake lock is never renewed

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:142-144`, `:240`
- **Problem:** The partial wake lock is acquired once with a fixed six-hour timeout. A long 4K video, image sequence or AI-smoothed export can run past six hours; at exactly that point the lock expires silently, and Android 15+ also applies its six-hour limit to the chosen `mediaProcessing`/`dataSync` foreground service. Nothing checks `isHeld` or re-acquires the lock afterwards.
- **Fix:** Acquire the lock in short slices (for example 10 minutes) and re-acquire it from the progress callback or service tick while `ExportRun.running` is true. Release it immediately when the run ends, and log a warning if re-acquisition fails.
- **Impact:** High — an unattended long export loses its CPU guarantee and can stall or crawl when the screen turns off, while the notification still claims progress.
- **Effort:** S

### 2. `resumeService` clears its retry flag before the restart succeeds

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:51-58`
- **Problem:** `serviceGone` is set to `false` before `startForegroundService` is called. If the call throws, the catch only logs; the flag stays false, so every later `resumeService` call returns at line 52 and the export keeps running without its foreground service.
- **Fix:** Clear `serviceGone` only after a successful start, or restore it to `true` in the catch and retry with a bounded backoff on the next foreground transition.
- **Impact:** Medium — one transient background-start restriction permanently removes the notification, wake lock and foreground priority from a running export.
- **Effort:** S

### 3. Non-FGS start failures leave the export running without a service

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:40-48`
- **Problem:** `begin` catches every `Exception` from `startForegroundService` but only aborts the export for `ForegroundServiceStartNotAllowedException`. A `SecurityException` from a missing foreground-service type permission, an `IllegalArgumentException`, a `RemoteException` or a disabled service is logged as "the export runs without its notification" and `running` stays true.
- **Fix:** Distinguish expected notification/FGS denials from service-start failures. For any failure that prevents `startForeground`, either cancel the run and report it, or hand the work to a job that does not require a foreground service. Do not silently continue.
- **Impact:** Medium — the export can spend hours with no notification, no wake lock and no foreground priority, making process death likely.
- **Effort:** M

### 4. Notification stays at 100% with a live Cancel action during verification and saving

- **File:** `shared/kotlin/app/absentmotion/export/Exporter.kt:93-98`, `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:340`, `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:724-733`, `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:194-207`
- **Problem:** The encoder calls `progress(1f)` before `Exporter` runs `written.verified(...)`; the background save in `ExportScreen` is wrapped in `NonCancellable`. The foreground notification therefore shows 100% and an active Cancel action while verification and MediaStore copying can take many seconds or minutes. Tapping Cancel during this phase cannot interrupt the `NonCancellable` save and gives no visible feedback.
- **Fix:** Add an explicit verifying/saving phase with an indeterminate notification title (for example "Verifying export") and remove or disable the Cancel action while the save is non-cancellable. End the foreground service as soon as the file work is complete.
- **Impact:** Medium — users see a stuck 100% notification, retry exports, and keep the foreground service and wake lock alive longer than necessary.
- **Effort:** S

### 5. `START_NOT_STICKY` plus in-memory run state loses exports on process death

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:147`, `:22-30`
- **Problem:** All run metadata (`running`, `progress`, `title`, `outcome`, the cancel callback) lives only in the `ExportRun` singleton. The service returns `START_NOT_STICKY`, never persists a job record and has no restart path. If Android or an OEM kills the process during a multi-hour export, the work disappears and the user receives no failure notice.
- **Fix:** Persist a small run record (scene id, kind, settings, output target, start time) before starting the service and mark it abandoned on the next launch, or move the export to a WorkManager/foreground-worker pipeline with a resumable checkpoint. At minimum, show an "export was interrupted" result next time.
- **Impact:** High — hours of rendering are lost with no user-visible explanation, and staged files are only cleaned up later.
- **Effort:** L

### 6. FGS timeout restart depends on a later `Activity.onPause`

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:213-221`, `android/src/main/kotlin/app/absentmotion/MainActivity.kt:961-966`
- **Problem:** When the foreground-service timeout fires while the export screen is visible, the service stops its foreground state and sets `serviceGone`. The only code that restarts it is `MainActivity.onPause`. If the activity is already paused, or the user stays on the screen, the export runs without a foreground service until another pause happens.
- **Fix:** Restart the foreground service immediately from the timeout path with a fresh notification/type, or convert the remaining work to a user-started job. Do not make foreground protection depend on a UI lifecycle callback.
- **Impact:** Medium — a long export can remain unprotected for an arbitrary part of its run after the six-hour cap.
- **Effort:** M

### 7. `onStartCommand` is not tied to a startId and reinitializes per start

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:122-147`, `:183`
- **Problem:** Every start, including a duplicate resume or a notification action, recreates the channel, resets `shown`/`titled`, calls `startForeground` again and reposts the 500 ms tick. The cancel path and `finish()` call `stopSelf()` without the current `startId`, so a late stop cannot tell whether a newer start is still active.
- **Fix:** Track `lastStartId`, use `stopSelfResult(lastStartId)`, and only initialize the channel/notification/tick on the first start. Make repeated starts idempotent and ignore stale ones.
- **Impact:** Low — redundant notification and tick work per start, plus a service-lifecycle race when export start and finish overlap.
- **Effort:** S

### 8. Cancel leaves the ongoing notification at the old progress until the next tick

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:123-129`, `:152-160`
- **Problem:** The cancel action only calls `ExportRun.cancel()` and returns; the notification keeps its old percentage and Cancel action until the export coroutine observes cancellation and the next 500 ms tick runs `finish()`. If an encoder call is blocking, that can take much longer.
- **Fix:** On `ActionCancel`, immediately replace the notification with a non-cancellable "Cancelling…" state (or remove the foreground notification and stop the service), then let the export coroutine clean up.
- **Impact:** Low — users tap Cancel repeatedly, generating extra service starts and notification posts, and cancellation feels broken.
- **Effort:** S

### 9. Completion is lost when notifications are denied, and detach can leave a stuck notification

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:168-191`
- **Problem:** `finish()` calls `STOP_FOREGROUND_DETACH` and then posts the completion/failure notification. `post()` catches only `SecurityException` and logs it; on Android 13+ with `POST_NOTIFICATIONS` denied (or revoked mid-run) the result cannot be shown. `ExportRun.outcome` is never read by the UI, so the user gets no completion or failure signal anywhere. If the post fails after detach, the old ongoing progress notification can remain.
- **Fix:** Check `areNotificationsEnabled()` and the export channel before detaching. On failure use `STOP_FOREGROUND_REMOVE`, persist the outcome, and surface it in the app the next time it opens. Alternatively keep the foreground service until the result notification is confirmed posted.
- **Impact:** Medium — a background export can finish or fail invisibly, and a stale ongoing notification may need to be cleared manually.
- **Effort:** S

### 10. Progress and completion share one silent LOW-importance channel

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:130-131`, `:175-181`, `:194-207`
- **Problem:** Both the ongoing progress notification and the completion notification use the single `"export"` channel at `IMPORTANCE_LOW`. A user who wants a completion alert must also accept whatever progress behavior the channel has, and cannot silence progress while keeping completion audible; conversely, muting the channel hides completion too.
- **Fix:** Create two channels: a silent `LOW` progress channel and a `DEFAULT` completion channel. Post the final notification on the completion channel and keep the progress channel for the foreground service.
- **Impact:** Low — notification control is coarser than the two distinct events and completion is easy to miss.
- **Effort:** S

### 11. Unexpected `onDestroy` leaves the run marked as service-backed

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:229-233`
- **Problem:** `onDestroy` only removes the tick and releases the lock. It does not set `serviceGone`, cancel the run, or tell `ExportRun` that its service disappeared, and there is no flag distinguishing the expected `stopSelf()` path from an OEM/system stop. The export can continue with no tick, notification or wake lock.
- **Fix:** Track an explicit `finishing` flag; when destruction is unexpected and the run is still active, set `serviceGone` and schedule a restart, or cancel and end the run with a visible failure. Do the same bookkeeping in `onTimeout`.
- **Impact:** Medium — an OEM-initiated stop silently degrades the export with no recovery or completion report.
- **Effort:** S

### 12. A run that finishes after an FGS timeout has no service left to report it

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:152-160`, `:213-226`, `:61-66`
- **Problem:** The only caller of `finish()` is the service tick (plus `onTimeout`). After the visible-timeout branch stops the service, `ExportRun.end()` just flips in-memory state. If the export later completes or fails while the user is still on the screen, no service exists to post the outcome; the completion path is unreachable until another pause/resume cycle.
- **Fix:** Post completion/failure from `ExportRun.end` itself (or from an app-scoped result notifier), independent of the service. If the foreground service is gone, use a one-shot notification or persist the outcome for the next launch.
- **Impact:** Low to medium — long-export results can be invisible outside the currently visible screen, and failure has no notification path.
- **Effort:** M

### 13. Update progress is polled at 2 Hz for the whole download

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:84-95`
- **Problem:** The watcher sleeps 500 ms and calls `Updater.downloadStep(id)` every time, even when the step and byte count are unchanged (waiting for a retry, stalled network, verification). A five-minute download wakes the main looper roughly 600 times; a stuck download keeps doing it indefinitely.
- **Fix:** Drive the notification from a conflated `StateFlow`/`snapshotFlow` of the download step, sample at most once per second for the notification, and stop the loop when the step leaves `Downloading`/`Checking`. Do not poll when nothing can change.
- **Impact:** Medium — continuous main-thread wakeups compete with the download UI and other app work.
- **Effort:** S

### 14. A notification is posted whenever any byte arrives, not when its content changes

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:86-94`
- **Problem:** `if (done != shown)` is effectively true on every 500 ms tick while bytes are arriving, so the service rebuilds and posts a notification twice per second. For a 100 MB APK at 1 MB/s that is about 600 posts, even when the rounded MB text and integer percentage are unchanged.
- **Fix:** Post only when the integer percentage or the rendered MB text changes (for example require a 1% or 0.5 MB delta), and always post the final 100% state before switching to the result notification.
- **Impact:** Medium — notification-manager IPC, string formatting and allocations run for the entire download for almost no visual change.
- **Effort:** S

### 15. `canNotify()` performs two binder calls on every progress tick

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:93`, `:190-193`
- **Problem:** The progress loop calls `canNotify()` before every post. That method calls `areNotificationsEnabled()` and `getNotificationChannel(...)`, both binder round trips to the system notification service, so an active download generates roughly four binder calls per second just to decide whether to update.
- **Fix:** Cache the result in a service field at start/resume and invalidate it when the app returns to the foreground or the user changes notification settings. If live changes matter, use a coarse one-time check per download rather than a per-tick check.
- **Impact:** Medium — continuous IPC from the main thread during the whole update download.
- **Effort:** S

### 16. Two `NumberFormat` instances and a locale lookup per notification

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:105-108`, `:31-32`
- **Problem:** `updateMegabytes()` creates a new `NumberFormat` for the done value and another for the total on every notification. `progressNotification` also reads `resources.configuration` and builds the same total string and two formatted arguments each time, although only `done` changes.
- **Fix:** Cache one `NumberFormat` for the service lifetime and precompute the formatted total (or the full "x of y" prefix) when the download starts. Format only the changing value per tick.
- **Impact:** Low — repeated locale-data lookups and short-lived allocations twice per second cause unnecessary GC churn.
- **Effort:** S

### 17. Both progress `PendingIntent`s are rebuilt on every update

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:109-123`, `:141-143`
- **Problem:** Every notification build calls `openApp()` (new `Intent` plus `PendingIntent.getActivity`) and creates a fresh cancel `PendingIntent.getService` with `FLAG_UPDATE_CURRENT`. These are binder-backed objects whose identity and extras do not change between progress updates.
- **Fix:** Create the open-app and cancel `PendingIntent`s once per download (or once per service instance) and reuse them in each builder. Only the notification content should change.
- **Impact:** Low — two extra binder calls and several allocations twice per second for the whole download.
- **Effort:** S

### 18. Progress runs on a DEFAULT-importance channel while asking for `PRIORITY_LOW`

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:61-62`, `:113-119`, `:136-138`
- **Problem:** The `"update_download"` channel is created with `IMPORTANCE_DEFAULT`. On Android 8+ the channel importance overrides `setPriority(PRIORITY_LOW)`, so the ongoing progress notification is a default-importance notification. The result notification shares the same channel, meaning progress and result cannot be tuned independently.
- **Fix:** Use a silent `LOW` channel for the ongoing progress notification and a separate `DEFAULT` channel for the result. Keep the foreground notification on the progress channel.
- **Impact:** Low — progress is noisier than intended and users who silence it also silence the install result.
- **Effort:** S

### 19. A duplicate start returns before entering the foreground

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:58`
- **Problem:** If `onStartCommand` receives the same `downloadId` while the watcher is active, it returns `START_NOT_STICKY` immediately without calling `startForeground`. The service was started with `startForegroundService`, so that startId has not satisfied the five-second foreground requirement; a repeated start (service re-creation, retried intent or future caller) can trigger the "did not then call Service.startForeground()" crash/ANR.
- **Fix:** Ensure the service is already foreground (or call `startForeground` idempotently) before the duplicate guard, and use `stopSelfResult(startId)` if the duplicate should be discarded.
- **Impact:** Low — rare but severe lifecycle failure during an update start.
- **Effort:** S

### 20. The progress watcher runs on `Dispatchers.Main`

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:35`, `:81-95`
- **Problem:** `MainScope()` runs the 500 ms loop, state reads, notification formatting and `notify` calls on the main looper. Whenever the UI is busy, notification updates are delayed, and the notification work itself adds two main-thread tasks per second on top of the download.
- **Fix:** Run the watcher and notification construction on `Dispatchers.Default`/`IO`, keeping only service lifecycle calls on the main thread. Use a conflated flow so slow notification IPC cannot queue up updates.
- **Impact:** Medium — reduced main-thread contention and steadier notification progress during downloads.
- **Effort:** S

### 21. A killed update process does not resume the download

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:102`, `android/src/main/kotlin/app/absentmotion/ui/home/Updater.kt:293-341`
- **Problem:** The service is `START_NOT_STICKY` and the actual download job belongs to the process-wide `Updater.scope`. If the process is killed, both disappear; the `.part` file and its resume support at `Updater.kt:310` are never used to restart automatically. The next launch only reports an interrupted update.
- **Fix:** Use WorkManager/JobScheduler for the download or restart the service from `Updater.atLaunch` when a partial file and flow record exist. Persist the download id and target release so the existing resume path can continue.
- **Impact:** Medium — a large APK can be re-downloaded from scratch or left failed after a process kill.
- **Effort:** M

### 22. The notification ignores the `waiting` retry state

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:86-93`, `:105-124`, `android/src/main/kotlin/app/absentmotion/ui/home/Updater.kt:46`, `:307`
- **Problem:** `UpdateStep.Downloading.waiting` is set while the downloader backs off between retries, and the in-app dialog shows a "reconnecting" message. `progressNotification` only receives `done` and `total`, so the notification keeps showing the old percentage and normal "downloading" text during retry waits of 2–10 seconds (repeated up to eight attempts).
- **Fix:** Pass the waiting flag into `progressNotification`, switch to an indeterminate bar and a reconnecting string while waiting, and restore determinate progress when bytes flow again.
- **Impact:** Low — the notification looks frozen during retries and encourages users to cancel/restart a download that is still working.
- **Effort:** S

### 23. `keepNotice` does a synchronous fsync and a second flow write on the service main thread

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:134`, `android/src/main/kotlin/app/absentmotion/ui/home/Updater.kt:474-485`, `shared/kotlin/app/absentmotion/library/ProjectStore.kt:365-380`
- **Problem:** `postResult` calls `Updater.keepNotice` on the service main thread. That method calls `writeAtomically` with the default `sync = true`, which writes a temp file and calls `FileDescriptor.sync()`, then calls `writeFlow` again with `writeText`. The flow was already written when the download began. A slow flash or a stalled fsync blocks the main thread exactly when the download completes.
- **Fix:** Make `keepNotice` a suspend/IO operation, or move it into the existing `Updater` download job before it signals completion. Write the notice atomically, but skip the redundant flow rewrite unless its timestamp needs refreshing.
- **Impact:** Medium — tens to hundreds of milliseconds of main-thread disk latency can delay the result notification and jank the UI.
- **Effort:** S

### 24. Two independent progress pipelines drive one download

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/Updater.kt:316-322`, `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:81-95`
- **Problem:** `Updater.download` dispatches a `Progress` event to the main thread every `size / 200` bytes, updating the Compose step and causing recomposition. Separately, `UpdateService` polls the same step twice per second and rebuilds the notification. One download therefore has two main-thread progress producers/consumers with different cadences.
- **Fix:** Expose one conflated progress `StateFlow` (bytes and waiting state) from `Updater`, let the dialog collect it, and let the service sample it at 1 Hz for notifications. Remove the service-side polling loop.
- **Impact:** Medium — eliminates duplicate scheduling and keeps UI and notification progress consistent.
- **Effort:** M

### 25. Update wake lock has the same fixed six-hour expiry

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:78-80`, `:181`
- **Problem:** The partial wake lock is acquired once for six hours and never renewed. The download has no overall deadline and can legitimately spend a long time on a very slow or repeatedly retrying connection; after six hours the lock expires and screen-off downloads can be suspended while the service still claims to be working.
- **Fix:** Renew the lock from the progress/notification loop, or acquire it per active download segment with a short timeout. Release it as soon as the download job ends, including failure paths.
- **Impact:** Low — rare but possible on very slow networks; the service otherwise has no CPU guarantee.
- **Effort:** S

### 26. `canNotify()` is called from the update dialog's composition

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:132`, `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:190-193`, `android/src/main/kotlin/app/absentmotion/ui/home/Updater.kt:316-322`
- **Problem:** `UpdateFlowDialog` reads `Updater.step`, so every progress-state change (roughly 200 per download, plus waiting/checking transitions) recomposes the dialog. Each recomposition evaluates `UpdateService.canNotify(context)`, which performs `areNotificationsEnabled()` and `getNotificationChannel(...)` binder calls, just to choose a hint string.
- **Fix:** Compute the notification capability once per dialog/download in a `remember` or a lifecycle-aware state holder, refresh it on `ON_RESUME`, and pass the Boolean into `updateDownloadHint`. Do not query the notification manager from composition.
- **Impact:** Medium — hundreds of avoidable binder calls and main-thread work during a download.
- **Effort:** S

### 27. Export and update maintain separate notification-permission state

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:112`, `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1616`
- **Problem:** Updates store `notifyAsked` in `"update_settings"`, exports store the same key in `"export_settings"`. The two flows independently ask for `POST_NOTIFICATIONS`, and a denial/acceptance in one flow does not inform the other.
- **Fix:** Use one notification-permission coordinator and one preference key for the app, with a single rationale/settings flow. Both export and update starts should consult the same state.
- **Impact:** Low — users can be prompted twice and receive contradictory background-behavior hints.
- **Effort:** S

### 28. A single permission denial is treated as final

- **File:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:98-104`, `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:113-118`
- **Problem:** `NotifyAsk.ready` returns true whenever `asked()` is true, regardless of whether permission was granted. The "asked" preference is written before the system dialog is shown. After one denial, later background exports/updates proceed with notifications suppressed and never offer a rationale or a settings shortcut.
- **Fix:** Store the permission result, not just the fact that the prompt was shown. On later attempts, offer a rationale with a link to the notification settings when permission is denied, and only skip the prompt after a permanent denial.
- **Impact:** Medium — users can unknowingly run foreground work with no visible progress or completion signal.
- **Effort:** S

### 29. The export screen promises background safety even when notifications are denied

- **File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:568`, `:1565`, `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:61`
- **Problem:** Updates conditionally show `update_foreground_hint` when `canNotify` is false. Export always shows `export_running_leave` ("You can switch to other apps while the export runs") for all `BackgroundKinds`, after the permission prompt has been denied and the export proceeds without a notification.
- **Fix:** Mirror the update flow: when notifications are unavailable, show a foreground-only hint and/or a settings action before starting a background export. Do not claim the user can leave while the export has no visible notification.
- **Impact:** Low to medium — users background a long export that has no notification and may be killed, wasting the render.
- **Effort:** S

### 30. Update notifications are split across two channels and two IDs

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdatedReceiver.kt:14`, `:23`, `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:174`, `:178-179`
- **Problem:** "App updated" uses the `"updates"` channel and ID `4103`; "update ready/stopped" uses `"update_download"` and IDs `4104`/`4105`. The two channels have different importance, appear as separate user settings, and `clearResult` only knows about `4105`.
- **Fix:** Define one update-notification family with a shared channel/ID policy, or at least document and centralize the IDs and cleanup in one helper. Use the same importance decision for both completion messages.
- **Impact:** Low — inconsistent alerting and fragmented user settings for one feature.
- **Effort:** S

### 31. Package replacement posts a new notice without clearing the old install-ready one

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdatedReceiver.kt:20-34`, `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:179`, `:188`, `android/src/main/kotlin/app/absentmotion/MainActivity.kt:1027`
- **Problem:** `UpdatedReceiver` only posts ID `4103` and cancels nothing. The update service's result/progress IDs (`4105`/`4104`) are cleared only by `Updater.clearNotice` and `UpdateService.clearResult`. If a previous "ready to install" notification survives the package replacement, the new "app updated" notice can coexist with an obsolete install prompt, and `MainActivity.onResume` only cancels `4103`.
- **Fix:** Have the receiver (or app startup) cancel `UPDATED_NOTIFICATION_ID`, `UpdateService.ResultId` and `UpdateService.ProgressId` before posting the new notice, and centralize that cleanup with the update flow.
- **Impact:** Low — stale or duplicate update notifications after an APK replacement.
- **Effort:** S

### 32. `MainActivity.onResume` always cancels the update notification

- **File:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:1024-1027`
- **Problem:** Every resume performs a `NotificationManagerCompat.cancel(4103)` binder transaction, although that notification exists only briefly after a package replacement. Cold starts and every foreground/background cycle pay this main-thread IPC for a notification that is almost never present.
- **Fix:** Track whether the updated notice was posted (a process flag set by `UpdatedReceiver`, or a persisted flag), and cancel only when it may exist. Alternatively cancel it from the receiver when the user opens the app via its content intent.
- **Impact:** Low — one unnecessary binder call per resume, on the startup path.
- **Effort:** S

### 33. `clearNotice` deletes a file and cancels a notification on the main thread

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/Updater.kt:497-500`, `:263`, `:519`
- **Problem:** `clearNotice` runs on the caller's main thread from `proceed` (download start) and `commit` (install). It calls `notice(app).delete()` and `UpdateService.clearResult`, which issues a notification cancel, even when neither the notice file nor the result notification exists. Both operations sit on the critical path before starting the foreground service/installation.
- **Fix:** Move the cleanup to `Dispatchers.IO` (or fold it into the existing download/install job), guard both operations with `exists()`/a posted flag, and cancel `ResultId` only when a result was actually posted.
- **Impact:** Low — small but avoidable disk and binder work at every download start and install.
- **Effort:** S

### 34. `postResult` skips persistence whenever the app is calm

- **File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateService.kt:126-134`, `android/src/main/kotlin/app/absentmotion/ui/home/Updater.kt:474-485`
- **Problem:** `postResult` returns at the `Updater.calm()` check before calling `keepNotice`. If a download completes while the app is visible and idle, the result exists only in memory. If the process then dies before the user installs, `atLaunch` finds the flow record but no notice and restores the completed download as `Failed(Interrupted)`; the APK may be downloaded again.
- **Fix:** Persist the `NotInstalled`/`Failed` notice before the calm check, or persist it when the step transitions in `Updater` rather than in the notification path. Suppressing the notification for a calm app is fine; suppressing the durable state is not.
- **Impact:** Medium — a completed update is reported as interrupted after process death and can cause a redundant download.
- **Effort:** S

### 35. Notification permission state is read from disk during composition

- **File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:550`, `:1612-1627`, `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:66`, `:108-121`
- **Problem:** `rememberNotifyAsk` and `rememberUpdateNotifyAsk` call `getSharedPreferences(...).getBoolean(...)` while composing the export screen/update dialog. `ExportScreen` creates this state for every export kind, including Frame/FrameAs/Xml exports that never start a background service; `UpdateDialog` creates it whenever the update UI is composed, even if no update is available. The first access loads a separate preferences file synchronously on the main thread, and the activity-result launcher is registered even when the permission will never be requested.
- **Fix:** Initialize the permission state lazily on the first background export/available-update action, or preload it off the main thread into a shared notification-capability state. Register the launcher only when the flow can actually ask.
- **Impact:** Low — main-thread disk I/O and launcher registration on the first open of the export/update UI.
- **Effort:** S
