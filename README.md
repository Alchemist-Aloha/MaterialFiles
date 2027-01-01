# Material Files Extended (MFEX)

[本文中文版](README_zh-CN.md)

[![Release build status](https://github.com/Alchemist-Aloha/MaterialFiles/actions/workflows/release.yml/badge.svg)](https://github.com/Alchemist-Aloha/MaterialFiles/actions/workflows/release.yml) [![License](https://img.shields.io/github/license/Alchemist-Aloha/MaterialFiles?color=blue)](LICENSE)

An open source Material Design file manager, for Android 8.0+.

[Download the latest release](https://github.com/Alchemist-Aloha/MaterialFiles/releases/latest), built from every push to `master`.

[Help translation on Transifex](https://www.transifex.com/zhanghai/MaterialFiles/) ([Search Android & GNOME translations](https://translations.zhanghai.me/), [Microsoft language resources](https://learn.microsoft.com/en-us/globalization/reference/microsoft-language-resources), [MIME type translations](https://gitlab.freedesktop.org/xdg/shared-mime-info/-/tree/master/po))

## Changes in this fork

This is a fork of [zhanghai/MaterialFiles](https://github.com/zhanghai/MaterialFiles). It can be installed alongside the original app. Changes from the original:

- SFTP and SMB speed: Transfers send several requests at once, folders load faster and show files as they arrive, and searches read several folders at a time.
- Streaming: Playing remote files in other apps is smoother, reads less unneeded data and recovers from dropped connections.
- FTP and WebDAV reliability: Added FTP timeouts, detection of incomplete FTP transfers, and a fix for WebDAV uploads that could hang.
- Archives and sorting: ZIP files open without reading through the whole archive, archives with many files extract faster, and large folders sort faster.
- Image viewer: Swipe through the images inside an archive. Images on servers or in archives are cached and loaded ahead, and ones that fail to load can be retried.
- Syntax highlighting: The text editor uses [sora-editor](https://github.com/Rosemoe/sora-editor) with bundled TextMate grammars from [textmate-grammars-themes](https://github.com/shikijs/textmate-grammars-themes) for 100+ common code and config formats. Supports automatic detection with a manual language picker, line numbers, pinch-to-zoom, toggleable word wrap, light and dark themes matching Material 3, and files up to 10 MB.
- Markdown preview: The text editor can show `.md` files rendered, with GitHub-style tables, task lists and alerts. It doesn't run scripts or load anything from the internet, including remote images.
- Videos in mpv: Opening a video in mpv-android or mpvEx also adds the other videos in the folder as a playlist.
- Remote thumbnails: Kept on disk, so they don't have to be downloaded again.
- Installing APKs: Shows download progress for APKs on remote servers or inside archives.
- Up-to-date file lists: Open folders on servers refresh after changes made elsewhere.
- File operation fixes: Fixed several cases of lost or misplaced files when moving, replacing or renaming, and of partial files left behind by failed uploads.
- File icons: File and folder icons from [Material Icon Theme](https://github.com/material-extensions/vscode-material-icon-theme), chosen by file name, extension or folder name.
- Material 3 Expressive: Uses the newer design by default on all Android versions, with an expanding add menu, grouped settings, rounded menus and selections, and new loading indicators. Theme colors work with it too, and the default follows your wallpaper on Android 12+. The original design has been removed.
- Top bar: Stays in place when scrolling file lists by default. Turn on "Hide top bar when scrolling" in settings for the original behavior.
- Settings backup: Export all settings and servers to a file and import them on another device. Passwords, private keys and access tokens are never included, so enter them again after importing.
- No tracking: Removed Firebase Analytics and Crashlytics.
- Fewer dependencies: Requires Android 8.0+ (originally 6.0+), which allowed replacing several libraries with platform features. Most of the remaining ones are updated.
- Smaller APKs: Optional separate release APKs for each CPU type, with `./gradlew assembleRelease -PenableAbiSplits=true`.

Some of the performance work is adapted from other forks: [pgaskin](https://github.com/pgaskin/MaterialFiles), [jtn0123](https://github.com/jtn0123/MaterialFiles), [Axiz23](https://github.com/Axiz23/MaterialFiles), [hibobmaster](https://github.com/hibobmaster/MaterialFiles), [AoThen](https://github.com/AoThen/MaterialFiles), [KLGIT886](https://github.com/KLGIT886/MaterialFiles), [xxparthparekhxx](https://github.com/xxparthparekhxx/MaterialFiles), [OpenManager](https://github.com/uamo11/OpenManager) and [FM-Plus-Ultra](https://github.com/vincent71711/FM-Plus-Ultra).

## Preview

<p><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="32%" /> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="32%" /> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="32%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="32%" /> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="32%" /> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" width="32%" /></p>

## Features

- Open source: Lightweight, clean and secure.
- Material Design: Follows Material Design guidelines, with attention into details.
- Breadcrumbs: Navigate in the filesystem with ease.
- Root support: View and manage files with root access.
- Archive support: View, extract and create common compressed files.
- NAS support: View and manage files on FTP, SFTP, SMB and WebDAV servers.
- Themes: Customizable UI colors, plus night mode with optional true black.
- Linux-aware: Like [Nautilus](https://apps.gnome.org/Nautilus/), knows symbolic links, file permissions and SELinux context.
- Robust: Uses Linux system calls under the hood, not yet another [`ls` parser](https://news.ycombinator.com/item?id=7994720).
- Well-implemented: Built upon the right things, including [Java NIO2 File API](https://docs.oracle.com/javase/8/docs/api/java/nio/file/package-summary.html) and [LiveData](https://developer.android.com/topic/libraries/architecture/livedata).

## Why Material Files?

Because I like Material Design, and clean Material Design.

There are already a handful of powerful file managers, but most of them just aren't Material Design. And even among the ones with Material Design, they usually have various minor design flaws (layout, alignment, padding, icon, font, etc) across the app which makes me uncomfortable, while still being minor enough so that not everybody would care to fix it. So I had to create my own.

Because I want an open source file manager.

Most of the popular and reliable file managers are just closed source, and I sometimes use them to view and modify files that require root access. But deep down inside, I just feel uneasy with giving any closed source app the root access to my device. After all, that means giving literally full access to my device, which stays with me every day and stores my own information, and what apps do with such access merely depends on their good intent.

Because I want a file manager that is implemented the right way.

- This app implemented [Java NIO2 File API](https://docs.oracle.com/javase/8/docs/api/java/nio/file/package-summary.html) as its backend, instead of inventing a custom model for file information/operations, which often gets coupled with UI logic and grows into a mixture of everything ([example](https://github.com/TeamAmaze/AmazeFileManager/blob/master/app/src/main/java/com/amaze/filemanager/filesystem/HybridFile.java)). On the contrary, a decoupled backend allows cleaner code (which means less bugs), and easier addition of support for other file systems.

- This app doesn't use `java.io.File` or parse the output of `ls`, but built bindings to Linux syscalls to properly access the file system. `java.io.File` is an old API missing many features, and just can't handle things like symbolic links correctly, which is the reason why many people rather parse `ls` instead. However parsing the output `ls` is not only slow, but also [unreliable](https://news.ycombinator.com/item?id=7994720), which made [Cabinet](https://github.com/aminb/cabinet/blob/master/app/src/main/java/com/afollestad/cabinet/file/root/LsParser.java) broken on newer Android versions. By virtue of using Linux syscalls, this app is able to be fast and smooth, and handle advanced things like Linux permissions, symbolic links and even SELinux context. It can also handle file names with invalid UTF-8 encoding because paths are not naively stored as Java `String`s, which most file managers does and fails during file operation.

- This app built its frontend upon modern `ViewModel` and `LiveData` which enables a clear code structure and support for rotation. It also properly handles things like errors during file operation, file conflicts and foreground/background state.

In a word, this app tries to follow the best practices on Android and do the right thing, while keeping its source code clean and maintainable.

Because I know people can do it right.

[Nautilus](https://wiki.gnome.org/Apps/Files) is a beautifully-designed and user-friendly file manager on Linux desktop, and it's fully Linux-aware. [Phonograph](https://github.com/kabouzeid/Phonograph) is an open source Material Design music player app (which I've been using for years), and it has just the right Material Design and implementation.

So, it's time for yet another Android file manager.

## Inclusion in custom ROMs

Thank you if you choose to include Material Files in your custom ROM! However since I've received several user complaints due to improper inclusion, I'd like to offer some suggestions on including this app properly for the good of end users:

- Please don't replace the AOSP [DocumentsUI](https://android.googlesource.com/platform/packages/apps/DocumentsUI/) app with this app. This app is not designed to replace DocumentsUI and can't handle a number of functionalities in DocumentsUI - in fact, it relies on DocumentsUI to do things like granting external SD card access.

- Please make sure this app can be uninstalled or at least disabled. Some users may not want this app for a variety of reasons, and get very upset when they can't remove it.

- Please avoid conflict with the Play/F-Droid version of this app. App stores cannot update apps signed with a different certificate, so you can either ship an APK that's signed by me (or F-Droid) so that users will be able to update it on Play/F-Droid, or fork this project and rename the package name when you need to sign the APK with a different certificate and potentially making other changes.

## License

    Copyright (C) 2018 Hai Zhang

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
