[← README](../README.md)

# 3. How it works

Package `com.mediacutter`, one activity, Jetpack Compose, Media3 1.6.1. No DI framework: `MediaCutterApp` builds the few long-lived objects by hand, as in Media Viewer.

## Layers

| Package | What it holds |
| --- | --- |
| `domain/` | Pure Kotlin with unit tests: `Cut`, `FrameTable`, `Scenes`, `TimelineLayout`, `Snap`, `Ruler`, `ExportPlan`, `SaveNames`, `AnimPlan`, `EditHistory`, `Grey` |
| `data/media/` | `Sources` (opening a file), `VideoFrames` (frame table and analysis of a video), `AnimDecoder` (`Anim`, `AnimCanvases`, `PlatformWebpEncoder`), `Thumbs` (filmstrip thumbnails) |
| `data/anim/` | Animated containers in pure Kotlin: `GifCodec`, `GifIndex`, `WebpAnim`, `ApngAnim` (readers) and `GifWriter`, `WebpWriter`, `ApngWriter` |
| `data/save/` | `Saves`: video saves through Media3 Transformer, animated saves through the writers |
| `data/fs/`, `data/meta/` | `Paths` (URI to path), `FileTypes`, `Drafts`, `Trash`, `MetaStore` (frame table cache) |
| `ui/`, `ui/cut/` | `AppState` (navigation, the open editor), `CutEditor` (editor state), `CutScreen`, `Timeline`, `Preview`, `ScenesView`, `SaveDialog` |

## The cut

A source frame is addressed by its index, never by time, so variable frame rates and GIF delays need no special case. `FrameTable` holds per frame the presentation time (µs), the keyframe flag, and the analysis values `diff` and `mean` (NaN until analysed).

`Cut` is an immutable list of segments `(source, firstFrame, lastFrame, removed, boundaryKind, label)` in output order. Every edit (split, remove, move a boundary, merge, reorder, regroup) is a function `Cut -> Cut`; one that doesn't apply returns the same instance, so no undo step is recorded. `EditHistory` keeps snapshots for undo and redo, and merges the steps of one edge drag. A draft is the cut as text (`CutCodec`), saved by `Drafts` under the source's path, size and modification time.

## Analysis and scenes

On opening, `Sources` builds the frame table without decoding: `MediaExtractor` sample times and sync flags for video, the container readers for GIF, WebP and APNG. Analysis then decodes every frame to 64×64 grey (`MediaCodec` for video, the frame readers for animations) on a background thread, progressively and cancellably, and stores `diff` and `mean`. `MetaStore` caches tables and arrays per file, so reopening a file or changing the sensitivity decodes nothing.

`Scenes` turns the arrays into groups: a hard boundary where `diff` jumps well above its local median, blank groups from very dark or bright frames, static groups with a near-zero median `diff`, and long groups divided evenly. `regroup` replaces only boundaries the detector made; a `USER` boundary stays.

## Editor screen

`CutEditor` owns the cut, history, current frame, selection, marks and analysis state; its operations are cheap and run on the main thread, while decoding runs in its coroutine scope off it. `CutScreen` picks a layout from the window size and the fold state (`androidx.window` `FoldingFeature`, collected in `MainActivity`), and routes keys while its root has focus.

`Timeline` draws the filmstrip from `TimelineLayout` (frame index to x, removed blocks as stubs when hidden) under a fixed playhead. `Thumbs` decodes only the thumbnails on screen, newest request first, with the nearest decoded frame standing in meanwhile. `Preview` uses one ExoPlayer with exact seeks for video and the app's own decoders for animations. *Play result* seeks the same player over removed blocks, because `CompositionPlayer` is still experimental in Media3 1.6.

## Saving

`ExportPlan` turns the kept segments into clips: frame ranges with start and end times, moved to keyframes for *No quality loss*. `SaveNames` picks `name.cut.ext` or `name.part-NN.ext`. `Saves` runs every save in the application scope, so leaving the editor doesn't stop it, writes to `name.part`, and renames it when complete; *Replace original* moves the original through `Trash`, with *Undo*.

- **Video.** One clipped `EditedMediaItem` per clip in one `EditedMediaItemSequence`, exported by Media3 Transformer. In keyframe mode the composition transmuxes; when `ExportResult` reports that the video was not transmuxed, or the export fails, the file is deleted and a message offers *Save exact*.
- **Animations.** `AnimPlan` decides per kept frame whether its bytes can be copied or it must be composed. A frame is composed when the canvas under it differs from the source's (the first frame after a cut, and frames after it until the canvas matches again). `AnimCanvases` composes those frames from the source; `GifWriter` (own LZW and palette), `WebpWriter` (platform WebP encoder for composed frames) and `ApngWriter` (own PNG encoder) write the file. Details in [todo.md](../todo.md) §13.2.

*Each kept block as its own file* runs one save per block, one after another; cancelling one stops the rest.

## Checks without the Android SDK

`tools/pure-tests.sh` compiles `domain/` and the container code with kotlinc and runs the JUnit tests. `tools/typecheck/run.sh` type-checks the whole app against Robolectric's `android-all`, the desktop Compose jars and hand-written stubs in `tools/typecheck/stubs` for Google-only libraries (Media3, activity, lifecycle, androidx.window, …). Android-only Compose APIs that desktop Compose lacks get shims in `tools/typecheck/stubs/platform`.
