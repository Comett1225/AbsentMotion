---
title: Privacy and license
group: Help
order: 2
summary: What the app keeps, what it sends, and the license it is released under.
---
AbsentMotion does not collect, store or share personal data. There is no account, no advertising, no analytics and no tracking. This page summarizes the privacy policy; the full text is in the file [PRIVACY.md](@privacy-file) of the source code.

## Your projects and media

Projects, imported pictures, videos and audio, and everything you export stay on your phone. The photo, video and audio permissions let the app show your library and use the files you pick, on the phone. Nothing is uploaded.

The camera and microphone permissions are only used by the in-app camera, while it is open. Recordings are saved on the phone. Backups are written to Documents/AbsentMotion on the phone and stay there.

While an export runs, the app shows its progress in a notification, so the export can continue when you switch to another app. On Android 13 and newer it asks for the notification permission at the first export; exports work the same if you say no.

If the app closes unexpectedly it keeps a crash log in its own storage: when it happened, the reason in one sentence, the app and Android versions, the phone model, what you were doing and the technical error. Only the last 20 are kept, they are not included in phone backups and they are never sent anywhere. You can read, copy or delete them in Settings.

## When the app uses the internet

The app asks for the internet permission for these things only:

- **Fonts.** When you pick one of the downloadable fonts, the app downloads it from Google Fonts. Google receives the request for that font and your IP address, as for any web request. Searching fonts loads the list of Google Fonts families from fonts.google.com once a week; the search itself runs on your device and nothing you type is sent.
- **Auto captions.** The first time you generate captions, the app tells you the size of the speech model (about 264 MB, or about 874 MB for Higher precision) and downloads it from Hugging Face. Recognizing speech runs on the phone.
- **Background removal.** The first time you remove a background, the app downloads its model once (about 3 MB) from GitHub. The cut-out itself runs on the phone.
- **AI Enhance, AI Smooth and Reduce Noise.** The first time you use one of them, the app tells you the size of the model it needs (about 1 to 32 MB) and downloads it from GitHub. The AI work itself runs on the phone.
- **AI background removal 2.0.** Only if you choose AI background removal 2.0 for removing backgrounds, the app downloads its model once (about 62 MB) from GitHub. The cut-out itself runs on the phone.
- **Remove Object.** The first time you use it, the app tells you the size of the model it needs (about 15 MB Light or 98 MB Strong) and downloads it from GitHub. Removing the object runs on the phone.
- **Video Downloader.** Only if you use Tools > Video Downloader: the first time, the app downloads its add-on (about 25 MB): Python from `python.org` and yt-dlp from GitHub (`github.com`, served from `objects.githubusercontent.com` or `release-assets.githubusercontent.com`). While the add-on is installed, it asks GitHub at most once a day whether there is a newer yt-dlp and downloads it if there is. When you paste a link, the add-on contacts that website (for example YouTube, Instagram or TikTok) to read the video's details and download the parts you choose, the same as a web browser would; the files are saved on the device.
- **Links you give the app.** When you paste or drop an `https` link to a picture or video, or use Import project from link, the app downloads that file from the address you gave, following its redirects to other addresses. That site sees your IP address, as for any web request.
- **Update check.** If you allow it (the app asks once; the switch is in Settings), each time it opens the app makes one normal HTTPS request to GitHub to read the latest version number, and reads the project's README there to keep the Discord and feedback links up to date. With Community effect packs added, it also checks GitHub once a day for changes to those packs. Nothing else is sent. GitHub sees your IP address, as for any web request.

On a computer, while "Show in Discord status" is on, the app tells the Discord app on the same computer that AbsentMotion is open (no project details); nothing goes online from AbsentMotion for this.

Opening the Community tab loads the list of shared presets and bundles and their pictures from GitHub, a preset's picture is drawn from that preset's file, and Add downloads the item you pick; nothing is uploaded. Nothing else is sent anywhere. Text to speech uses the voices already on the phone and works offline.

## Children

The app is not directed at children and collects nothing from anyone.

## License and source

AbsentMotion is free and open source, released under the [GNU General Public License v3.0](@license-file). Its source code is on the [project page on GitHub](@repo). The third-party software it uses (Skia, whisper.cpp, RNNoise, LAME, AndroidX Compose and others) and their licenses are listed in [THIRD_PARTY_NOTICES.md](@notices-file) and in the app: Settings, About, **Open source licenses**.

AbsentMotion is an independent project. It is not affiliated with, endorsed by or sponsored by any other app maker; names of other products belong to their owners.

## Questions

Ask through the [issues page](@issues) of the repository.
