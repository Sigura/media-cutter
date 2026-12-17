[← README](../README.md)

# 3. How it works

Package `com.mediacutter`, one activity, Jetpack Compose, Media3 1.7.1. No DI framework: `MediaCutterApp` builds the few long-lived objects by hand, as in Media Viewer.

## Layers

| Package | What it holds |
| --- | --- |
| `domain/` | Pure Kotlin with unit tests: `Combine` (rules, plans and loss score of *Combine*), `Cut`, `FrameTable`, `Scenes`, `TimelineLayout`, `Snap`, `Ruler`, `ExportPlan`, `SaveNames`, `AnimPlan`, `Seams`, `DatasetClips`, `EditHistory`, `Grey` |
| `data/media/` | `Sources` (opening a file), `VideoFrames` (frame table and analysis of a video), `AnimDecoder` (`Anim`, `AnimCanvases`, `PlatformWebpEncoder`), `Thumbs` (filmstrip thumbnails) |
| `data/anim/` | Animated containers in pure Kotlin: `GifCodec`, `GifIndex`, `WebpAnim`, `ApngAnim` (readers) and `GifWriter`, `WebpWriter`, `ApngWriter` |
| `data/save/` | `Saves`: video saves through Media3 Transformer, animated saves through the writers; `SaveService` (foreground service while saves run) |
| `data/fs/`, `data/meta/` | `Paths` (URI to path, cache copies, media scan), `FileTypes`, `Drafts`, `Trash`, `MetaStore` (frame table cache) |
| `data/` | `CrashHandler` (from Media Viewer: an uncaught exception's report goes to a file and `CrashActivity` opens in its own `:crash` process), `Settings`, `Messages` |
| `ui/`, `ui/cut/` | `CrashActivity`, `AppState` (navigation, the open editor), `SettingsScreen`, `CutEditor` (editor state), `CutScreen`, `Timeline`, `Preview`, `ScenesView`, `SaveDialog` |

## The cut

A source frame is addressed by its index, never by time, so variable frame rates and GIF delays need no special case. `FrameTable` holds per frame the presentation time (µs), the keyframe flag, and the analysis values `diff` and `mean` (NaN until analysed).

`Cut` is an immutable list of segments `(source, firstFrame, lastFrame, removed, boundaryKind, label)` in output order. Every edit (split, remove, move a boundary, merge, reorder, regroup) is a function `Cut -> Cut`; one that doesn't apply returns the same instance, so no undo step is recorded. `EditHistory` keeps snapshots for undo and redo, and merges the steps of one edge drag. *Duplicate block* puts the same frames in the cut twice, so a `FramePos` alone doesn't say which copy the playhead or the selection is in: the editor keeps the block index as a hint, and `Cut.indexOf(p, hint)` picks the copy nearest it. A draft is the cut as text (`CutCodec`), saved by `Drafts` under the source's path, size and modification time.

## Analysis and scenes

On opening, `Sources` builds the frame table without decoding: `MediaExtractor` sample times and sync flags for video, the container readers for GIF, WebP and APNG. Analysis then decodes every frame to 64×64 grey (`MediaCodec` for video, the frame readers for animations) on a background thread, progressively and cancellably, and stores `diff` and `mean`. Video luma is stretched from limited range (16–235) to 0–255 unless the format says full range, and 10-bit output is read by its high byte (`Grey.fromYPlane`); frames after the decoder's last picture repeat it. Debug builds log when the preview shows a different frame than the table names after a seek. `MetaStore` caches tables and arrays per file, so reopening a file or changing the sensitivity decodes nothing.

`Scenes` turns the arrays into groups: a hard boundary where `diff` jumps well above its local median, blank groups from very dark or bright frames, static groups with a near-zero median `diff`, groups shorter than *Shortest group* joined to the neighbour across the weaker boundary, and long groups divided evenly. `DatasetClips` packs fixed windows into the groups detected with both length rules off, for *Dataset clips*. `Scenes.auto` picks *Longest* and *Shortest group* from the median length of the hard-cut groups. `regroup` replaces only boundaries the detector made; a `USER` boundary stays.

## Editor screen

`CutEditor` owns the cut, history, current frame, selection, marks and analysis state; its operations are cheap and run on the main thread, while decoding runs in its coroutine scope off it. `CutScreen` picks a layout from the window size and the fold state (`androidx.window` `FoldingFeature`, collected in `MainActivity`), and routes keys while its root has focus.

`Timeline` draws the filmstrip from `TimelineLayout` (frame index to x, removed blocks as stubs when hidden) under a fixed playhead; a long press grabs the nearest movable boundary (`TimelineLayout.boundaryNear`). `Thumbs` decodes only the thumbnails on screen, newest request first, with the nearest decoded frame standing in meanwhile. `Preview` uses one ExoPlayer with exact seeks for video and the app's own decoders for animations. *Play result* seeks the same player over removed blocks, because `CompositionPlayer` is still experimental in Media3 1.7.

## Saving

`ExportPlan` turns the kept segments into clips: frame ranges with start and end times, moved inward to keyframes for *No quality loss* (`FrameTable.reordered` says whether a copy can end at any frame), and picks the video bitrate from the source and *Quality*. `SaveNames` picks `name.cut.ext` or `name.cut-NN.ext`. `Saves` runs every save in the application scope, so leaving the editor doesn't stop it, and `SaveService` keeps the process in the foreground meanwhile. It writes to `name.part`, listed in `saving.txt` until done so a killed save's file is deleted on the next start, renames it when complete and runs a media scan. *Replace original* moves the original into `Trash`, which keeps it 7 days (entries with their time in `pending_trash.txt`) for *Undo* and the home screen's *Restore*.

A file with no path (`Paths.fromUri` knows `file://`, the external storage, media and downloads document providers, Media Viewer's FileProvider and MediaStore) is copied into `cache/opened/` and edited as a file. Its editor keeps no draft and saves to `Movies/MediaCutter` or `Pictures/MediaCutter`; the copy is deleted when the editor closes and no save reads it, or on the next start. For `ACTION_EDIT` the activity returns the saved files' MediaStore (or FileProvider) URIs with `setResult` and finishes.

- **Video.** One clipped `EditedMediaItem` per clip in one `EditedMediaItemSequence`, exported by Media3 Transformer; *Exact* passes the bitrate through `DefaultEncoderFactory`, *Without sound* removes the audio. With *Smooth seams*, a clip next to a seam gets a `SeamEffect`: a GL shader that adds the seam's difference picture (its end frames read with `MediaMetadataRetriever`, `Seams.residual`), weighted by `Seams.clipFades`, to the frames whose time from the clip's first frame matches. In keyframe mode the composition transmuxes; when `ExportResult` reports that the video was not transmuxed, or the export fails, the file is deleted and a message offers *Save exact*. Error codes become sentences (`exportErrorText`, `playbackErrorText`); the code goes to the log.
- **Animations.** `AnimPlan` decides per kept frame whether its bytes can be copied or it must be composed. A frame is composed when the canvas under it differs from the source's (the first frame after a cut, and frames after it until the canvas matches again). With *Smooth seams*, `Seams` finds the jumps next to a duplicated block (a kept block showing frames an earlier one showed) and gives the frames around each a fade; those frames are composed, and `FadedCanvases` adds the fade to their canvas. `AnimCanvases` composes those frames from the source; `GifWriter` (own LZW and palette), `WebpWriter` (platform WebP encoder for composed frames) and `ApngWriter` (own PNG encoder) write the file. Details in [todo.md](../todo.md) §13.2.

*Each kept block as its own file* runs one save per block, one after another; cancelling one stops the rest.

## Builds and checks

The real build is Gradle: `./gradlew assembleDebug testDebugUnitTest lintDebug`, run by `.github/workflows/build.yml` on every push, which keeps the debug APK as an artifact. `tools/make-test-videos.sh` writes test videos with the frame number burned in for the device checks.

`tools/pure-tests.sh` compiles `domain/` and the container code with kotlinc and runs the JUnit tests. `tools/typecheck/run.sh` type-checks the whole app against Robolectric's `android-all`, the desktop Compose jars and hand-written stubs in `tools/typecheck/stubs` for Google-only libraries (Media3, activity, lifecycle, androidx.window, …). Android-only Compose APIs that desktop Compose lacks get shims in `tools/typecheck/stubs/platform`.
