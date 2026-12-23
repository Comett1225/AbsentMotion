---
title: Code signing policy
site_only: true
summary: Who signs the Windows version of AbsentMotion, what is signed, and what the app sends over the internet.
---
Free code signing provided by [SignPath.io](https://about.signpath.io/), certificate by [SignPath Foundation](https://signpath.org/).

Releases are not signed yet. Signing starts with the first release after SignPath Foundation has issued the project's certificate.

## What is signed

The Windows files built from the [source code](@repo) by its GitHub Actions workflow: the app launcher `AbsentMotion.exe`, the engine `amdesktop.dll`, the updater `AbsentMotionSetup.exe` and the setup program (`-windows-x64-setup.exe`). Files made by other projects that ship inside the app are not signed with this certificate: the Java runtime's files are signed by JetBrains and Microsoft, and Skiko's `skiko-windows-x64.dll` (JetBrains) comes unsigned from its project. Windows shows SignPath Foundation as the publisher of the signed files.

## Team roles

- Committers and reviewers: the owner of the [repository](@repo). Changes from anyone else come as pull requests and are reviewed by the owner before they are merged.
- Approvers: the repository owner approves every release signing request by hand.

## Privacy

The full text is the [privacy policy](@privacy-file). The app has no account, analytics, telemetry or crash reporting and uploads nothing. It goes online only for:

- the update check, while "Check for a new version each time the app opens" is on (the app asks once) or when you tap Check for update; while that switch is on it also reads the project's README for the feedback links and, with Community effect packs installed, checks them for changes once a day
- an update you chose to download
- Google Fonts, when you search or pick a font, or open a project that uses one not yet on the device
- the models of the AI tools and captions, the first time you use them, after showing their size (Remove Object: about 15 MB Light or 98 MB Strong)
- the Community tab, after you press Connect
- the Video Downloader, when you use it, project links you enter and `https` links to pictures or videos you paste or drop, following their redirects

These are plain HTTPS downloads from GitHub, Google Fonts, Hugging Face, python.org (the Video Downloader on Android) and the sites of the links you give and where they redirect. Send between devices goes straight between your own devices on your local network, encrypted.

On a computer, while "Show in Discord status" is on, the app tells the Discord app on the same computer that AbsentMotion is open (no project details); nothing goes online from AbsentMotion for this.
