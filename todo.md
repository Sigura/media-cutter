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

Done, committed on `claude/media-cutter`, not yet tried on a device (no SDK in the build container):

- Steps 1–3: model, scene detector, frame tables and analysis with cache, editor screen (timeline, preview, action bar, ⋮ menu, keys, scenes grid / panel, undo, drafts), home screen and Open with / Edit / Share. `tools/pure-tests.sh`: 58 tests pass; `tools/typecheck/run.sh`: 0 errors.

Left, in order:

1. **Step 4, save video** (started: `MediaItem.ClippingConfiguration` stub added). To do: `data/save/Saves.kt` (tasks in `appScope`, progress through `Transformer.getProgress`, Cancel, `.part` then rename, `SaveNames.cutName`), `ui/cut/SaveDialog.kt` (mode Exact / No quality loss, *Replace original* through `Trash` with Undo, result length), wire it in `MainActivity.EditorHost` (now a placeholder message) and `Ctrl + S`; a *No quality loss* result whose `ExportResult.videoConversionProcess` isn't `CONVERSION_PROCESS_TRANSMUXED` is deleted and *Exact* offered. Clips: `ExportPlan.clips`, `setStartPositionUs` / `setEndPositionUs` (`C.TIME_END_OF_SOURCE` for the last frame), `setStartsAtKeyFrame` + `Composition.Builder.setTransmuxVideo/Audio` in keyframe mode. Stubs for `androidx.media3.transformer` (`Transformer` + `Builder` + `Listener`, `Composition` + `Builder`, `EditedMediaItem` + `Builder`, `EditedMediaItemSequence` + `Builder`, `ExportResult`, `ExportException`, `ProgressHolder`) from the 1.6.1 signatures. A *No quality loss* switch in ⋮ as well.
2. **Step 5, animated save**: `GifWriter`, `WebpWriter`, `ApngWriter` as planned in §13.2, with round-trip tests through `GifCodec` / `WebpAnim` / `ApngAnim`; composition of the frame after a cut through `Anim.open`.
3. **Step 6**: reorder blocks by drag (`Cut.move` exists, no UI yet), *Append file* in ⋮ (`AppState.append` and `CutActions.append` exist, no menu item yet), *Save each kept group as its own file* (`SaveNames.partName` exists).
4. Docs: move finished parts into `docs/FEATURES.md`, `docs/USAGE.md`, `docs/ARCHITECTURE.md` (new in this repo) and out of this file; README. Open one PR to `master` (the repo has no GitHub remote yet).

**verify** on a device: analysis decode speed, frame-exact seeking (table times = container time − first sample time, assumed equal to ExoPlayer and Transformer positions), `MediaMetadataRetriever` times for MPEG-TS, timeline smoothness at frame zoom, Transformer input for mkv / avi / ts, audio at cut points, saves surviving the app in the background (no foreground service yet), the animated writers in real viewers.
