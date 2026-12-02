---
title: Code signing policy
site_only: true
summary: Who signs the Windows version of AbsentMotion, what is signed, and what the app sends over the internet.
---
Free code signing provided by [SignPath.io](https://about.signpath.io/), certificate by [SignPath Foundation](https://signpath.org/).

## What is signed

The Windows files built from the [source code](@repo) by its GitHub Actions workflow: the engine `amdesktop.dll`, the updater `AbsentMotionSetup.exe` and the setup program (`-windows-x64-setup.exe`). The app launcher `AbsentMotion.exe` comes from the Java runtime's tools, and files made by other projects that ship inside the app, such as the Java runtime and Skiko from JetBrains, are not signed with this certificate. Windows shows SignPath Foundation as the publisher of the signed files.

## Team roles

- Committers and reviewers: the owner of the [repository](@repo). Changes from anyone else come as pull requests and are reviewed by the owner before they are merged.
- Approvers: the repository owner approves every release signing request by hand.

## Privacy

The full text is the [privacy policy](@privacy-file). The app has no account, analytics, telemetry or crash reporting and uploads nothing. It goes online only for:

- the update check, while "Check for a new version each time the app opens" is on (the app asks once) or when you tap Check for update; while that switch is on it also reads the project's README for the feedback links and, with Community effect packs installed, checks them for changes once a day
- an update you chose to download
- Google Fonts, when you search or pick a font, or open a project that uses one not yet on the device
- the models of the AI tools and captions, the first time you use them, after showing their size
- the Community tab, after you press Connect
- the Video Downloader, when you use it, and project links you enter

These are plain HTTPS downloads from GitHub, Google Fonts, Hugging Face, python.org (the Video Downloader on Android) and the sites of the links you give. Send between devices goes straight between your own devices on your local network, encrypted.
