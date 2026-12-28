# Media Cutter for Android

An Android app for cutting videos and animated images. Open a video or an animated GIF, WebP or APNG, remove blocks of frames on a timeline, and save the result as a new file next to the source. The source is never modified, unless you choose *Replace original*, and then it goes to the trash with *Undo*.

It is built in the spirit of Media Viewer and follows its rules:

- the UI never blocks: frame tables, analysis, thumbnails and saves run in the background;
- errors never interrupt: they show as a message at the bottom of the screen, never as a dialog;
- pure logic lives in `domain/` and has unit tests.

One APK runs on phones, tablets, foldables, Chromebooks, Samsung DeX and Android TV (Android 8.0+, API 26). It is driven by touch, with full keyboard, mouse and TV-remote support.

A desktop version for Linux runs the same editor and Combine screen on videos (through the system's ffmpeg) and animated GIF, WebP and APNG files. It comes as a .deb with its own Java runtime.

## Contents

1. [Features](docs/FEATURES.md)
2. [Using the app](docs/USAGE.md)
3. [How it works](docs/ARCHITECTURE.md)

Work still open and the items to check on a device are in [todo.md](todo.md) §13.3.

## Building and checking

Build with Android Studio or `./gradlew assembleDebug` (AGP 8.9, Kotlin 2.1, JDK 17).

Two checks run without the Android SDK and need only a JDK 17:

```sh
tools/pure-tests.sh        # unit tests of domain/ and the animated-image readers and writers
tools/typecheck/run.sh     # Kotlin type check of the whole app against desktop Compose and stubs
```

Both download kotlinc and their jars into `$TYPECHECK_WORK` (default `/tmp/media-cutter-typecheck`) on the first run. The type check uses hand-written stubs for Google-only libraries (`tools/typecheck/stubs`), so a call the real library lacks can still slip through; the Gradle build is the final word.

The desktop app runs from the source with `./gradlew :desktop:run [files…]`. `./build-deb.sh` builds the .deb into `release/` (`--variant release` for a ProGuard build, `--smoke-test` to start it once, `--install` to install it with apt); it checks for the JDK, `fakeroot`, `dpkg-deb` and `objcopy` and prints the apt command for what is missing. Videos need the `ffmpeg` package installed (`ffmpeg` and `ffprobe` on the `PATH`).
