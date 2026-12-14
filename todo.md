# TODO

Media Cutter is a separate app built in the spirit of Media Viewer (`~/media_viewer`): same stack, same rules (never block the UI, errors never interrupt, pure logic in `domain/` with unit tests). Sections 1–12 are Media Viewer's own todo; this repo starts at §13. Items marked **verify** are assumptions that still need a check on a device.

## 13. Cut editor for videos and animated images

Goal: open a video or an animated GIF / WebP / APNG, remove blocks of frames on a timeline, and save the result as a new file next to the source. The source is never modified.

### 13.1 Plan

1. **Model, scene detector, tests** (`domain/`, pure Kotlin)
   - `FrameTable`: per source frame its presentation time (µs), keyframe flag, and the analysis `diff` / `mean` (NaN until analysed). Positions are source frame indices, so variable frame rate and GIF delays work.
   - `Cut`: ordered segments `(source, firstFrame, lastFrame, removed, boundaryKind, label)`; every operation is `Cut -> Cut` (split, remove / restore, remove range, remove before / after, move boundary, merge with next, reorder, regroup). `CutHistory` (snapshot undo / redo, the `EditHistory` idea for immutable values). `CutCodec`: the draft as text.
   - `Scenes`: the detector of the task (hard cut, blank, static, longest group), thresholds applied to stored arrays, so the sensitivity slider regroups without decoding. `regroup` never moves a user's boundary.
   - `TimelineLayout` (x ↔ frame, removed blocks as stubs), `Snap` (edge snapping), `SaveNames` (`name.cut.ext`, numbered), `ExportPlan` (kept blocks → clips, keyframe mode).
   - Tests with synthetic arrays; `tools/pure-tests.sh` runs them.
2. **Frame table and analysis**: video via `MediaExtractor` (sample times + sync flags, no decode) and `MediaCodec` to 64×64 grey; GIF via the app's `GifCodec.FrameReader`; WebP / APNG via the existing container readers and an Android compositor. Progressive, cancellable, cached in `MetaStore` (path + size + mtime). Over 10 minutes of video: analysed only on *Find scenes*. **verify** decode speed.
3. **Editor screen for video**: preview (one ExoPlayer, exact seeks), transport, filmstrip timeline under a fixed playhead, action bar, ⋮ menu, keyboard / mouse / D-pad, undo, draft keyed by path + size + mtime. **verify** frame-exact seeking, timeline smoothness at frame zoom.
4. **Save video**: Media3 Transformer, one clipped `EditedMediaItem` per kept block in one `EditedMediaItemSequence`. *Exact* re-encodes to `.mp4`; *No quality loss* moves cuts to keyframes and transmuxes (`setTransmuxVideo/Audio`, `setStartsAtKeyFrame`); when the result was not transmuxed or the export fails, say so and offer *Exact*. Written to `.part`, then renamed; *Replace original* moves the original to the trash with Undo. **verify** mkv / avi / ts input, audio at cut points.
5. **Animated images**: editing through the frame readers; writers below.
6. **Scenes sheet**, sensitivity, bulk actions; reorder by drag, append a second file, save each kept group as its own file.

`CompositionPlayer` (Media3 1.6.1) is still experimental, so *Play result* seeks the one ExoPlayer over removed blocks instead.

### 13.2 Animated writers (the project has decoders only)

Common rule: a kept frame is copied byte for byte with its delay unless it depends on a frame that is no longer right before it. Such a frame (the first after each cut, and the first frame of the file when it isn't a full frame) is composed on the canvas from the source and written as a full frame. When the composed frame's own disposal would clear only part of the canvas (GIF *background* / *previous*, WebP *dispose*, APNG *background* / *previous*), the next frame is composed too, until a frame follows one that leaves the canvas as drawn. A frame that is self-contained (covers the canvas, no transparency or no blending) is always copied.

- **GIF** (pure Kotlin, `GifWriter`): `GifIndex` scans the byte range of every frame (its extensions + image descriptor + data). Output = header, logical screen descriptor and global table copied, the `NETSCAPE2.0` loop block copied, then frames. A composed frame gets its own local table: exact when the canvas has ≤ 255 colours, median cut otherwise, with one transparent index; LZW encoder of our own. When a composed frame has transparent pixels, the last frame before the cut is also written composed and full-canvas with disposal *background*, so the canvas is clear under it. Round trip checked with `GifCodec` in tests.
- **WebP** (`WebpWriter`, container in pure Kotlin): `RIFF` / `VP8X` (flags from the source) / `ICCP` and `ANIM` copied, kept `ANMF` chunks copied whole; a composed frame is a full-canvas `ANMF` (no blend) whose payload comes from `Bitmap.compress(WEBP_LOSSLESS)` (API 30+; lossy at quality 100 below), its `VP8L` or `ALPH` + `VP8 ` chunks taken out of the standalone file. `EXIF` / `XMP` copied after the frames.
- **APNG** (`ApngWriter`, pure Kotlin): signature, `IHDR` and the shared chunks copied, new `acTL` (kept frame count, loop count from the source), `fcTL` / `fdAT` renumbered; the first output frame's data is written as `IDAT`. A composed frame is encoded by our own PNG encoder in the source's colour type (RGBA8, RGB8, grey8, palette8 through the source `PLTE` / `tRNS`); a file with 16-bit or sub-byte samples that needs a composed frame can't be cut without loss and says so.

**verify**: the writers' output in Chrome, Firefox, the Android platform decoder and Media Viewer.

### 13.3 Status (2026-12-14)

Steps 1–6 and the layouts of step 7 are done and committed on `claude/media-cutter`; what they do is in `docs/FEATURES.md`, `docs/USAGE.md` and `docs/ARCHITECTURE.md`. `tools/pure-tests.sh`: 73 tests pass; `tools/typecheck/run.sh`: 0 errors. Nothing has run on a device yet (no SDK in the build container).

Left:

1. A Gradle build and a first run on a device.
2. Open the PR to `master`.
3. A foreground service for saves, if the device check below shows saves stop in the background.

**verify** on a device:

- Analysis decode speed; frame-exact seeking (table times = container time − first sample time, assumed equal to ExoPlayer and Transformer positions); `MediaMetadataRetriever` times for MPEG-TS; timeline smoothness at frame zoom.
- Transformer input for mkv / avi / ts; audio at cut points; *No quality loss* falling back to the *Save exact* offer.
- The animated writers' output in Chrome, Firefox, the Android platform decoder and Media Viewer.
- Saves surviving the app in the background (no foreground service yet).
- *Each kept block as its own file*: the saves run one after another, names `name.part-NN.ext`, *Cancel* stops the rest.
- Android TV: focus returns to the editor after ⋮ and after dialogs (Save, Sensitivity); the D-pad may not reach the scenes tiles in the wide layout.
- Mouse: the right-click block menu opens at the pointer on the timeline.
- Dragging tiles in the scenes grid (panel and sheet), including at the grid's edges.
- Playback: *Pause* stops *Play result* and the block loop; *Play* / *Play result* at the end of the cut start over, for video and animations.
- Home: a cut closed with Back shows at once under *Cuts in progress*; long press removes it, *Undo* brings it back.
- A save to a folder that can't be written to (SD card, another app's folder) names the folder in its message.
- Tabletop layout on a foldable: the preview ends at the hinge, the layout follows the fold opening and closing.

## 14. Fixes from the code review (2026-12-14)

Order of work, one commit per item; `tools/pure-tests.sh` and `tools/typecheck/run.sh` after each.

1. **Real build.** GitHub Actions workflow: `./gradlew assembleDebug testDebugUnitTest lintDebug` on every push, debug APK as an artifact. Fix what the first Gradle build reports.
2. **Bugs**
   1. Luma range: stretch limited-range Y (16–235) to 0–255 unless `KEY_COLOR_RANGE` says full; 10-bit output read as the high byte of each sample. Tests in `domain/`.
   2. Picker URIs: `media.documents` and `downloads.documents` in `Paths.fromUri`; with no path, copy the stream to the cache, edit the copy, save to `Movies/MediaCutter` or `Pictures/MediaCutter`, delete the copy when the editor closes.
   3. *Replace original*: trashed originals kept 7 days (time in the pending file), purged on start, listed on home with *Restore*.
   4. Analysis that ends early: the remaining frames get the last picture, so the table is complete.
   5. `MediaScannerConnection.scanFile` for the result, and for the original's path after *Replace original* and *Undo*.
   6. Leftover `.part` files: saves in progress recorded in a file, leftovers deleted on start.
   7. Manifest: `image/png` and `image/webp` only under `ACTION_EDIT` and `ACTION_SEND`.
   8. *Each kept block as its own file*: `name.cut-01.ext`.
3. **Device checks** with a test video (frame number burned in; mp4 with B-frames, mkv, webm, ts), fixed where confirmed:
   1. One time base for the frame table, preview and saved file; debug `VideoFrameMetadataListener` logging a shown frame that differs from the requested one.
   2. Export quality: bitrate from the source through `DefaultEncoderFactory` / `VideoEncoderSettings`; *Quality* in the save dialog (same as source / higher / smaller); HDR sources.
   3. Sound the device can't decode: *Save without sound* in the failure message; *Without sound* checkbox in the save dialog.
   4. Error texts: common Media3 error codes as plain sentences, the code in the log.
   5. Foreground service for saves: notification with progress and *Cancel*; screen kept on while a save runs in the foreground.
   6. Time to first timeline on a file over 2 GB; MP4 sample-table parser if slow.
   7. Several hardware decoders at once (4K HEVC).
   8. Thumbnail speed at frame zoom.
   9. Scrubbing on long-GOP files; pause the player when the activity stops.
4. **Smaller**: *static* and *blank* groups not divided by the longest-group rule; `setResult` with the saved URI for `ACTION_EDIT`; content descriptions on every icon button.

Ideas, only after asking: a *Dataset clips* preset, an audio waveform, slow cross-dissolve detection.
