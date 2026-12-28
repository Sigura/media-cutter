[← README](../README.md)

# 1. Features

✅ done · ◐ partly · ❌ not done. The app builds with Gradle (`assembleDebug`, `testDebugUnitTest`, `lintDebug`, also in GitHub Actions) but hasn't run on a device yet, so every row is checked only by the build, the unit tests and lint. What still needs a device is in [todo.md](../todo.md) §13.3 and §14.

### Opening files

| Feature | Status |
| --- | --- |
| Videos the device or the bundled FFmpeg decoders can play (mp4, mkv, webm, avi, ts, …) | ✅ |
| Animated GIF, WebP and APNG | ✅ |
| *Open a file* and *Combine files* on the home screen; *Open with*, *Edit* and *Share* from other apps (Media Viewer, file managers, galleries); PNG and WebP only under *Edit* and *Share* | ✅ |
| Several shared files (or *Open with* several): *Combine* side by side (best with 2–4 portrait files filling a 16:9 row; files that break a rule get a warning, not a lock; the row height can be typed in or set to the smallest file's or the screen's) or one after another, both offered with one preselected, with the losses of each plan and a quality-loss score; files can be removed or dragged into another order; the result opens in the editor, or, when another app opened them, the app goes back to it | ◐ output not checked on a device |
| Files without a path (picker, cloud, other apps' storage): copied to the cache with progress, saved to `Movies/MediaCutter` or `Pictures/MediaCutter`, no draft | ◐ not checked on a device |
| *Edit* from another app returns the saved file to it | ◐ not checked with Google Photos, Samsung Gallery or Files |
| File type from the extension, or from the first 200 bytes when the extension is missing or wrong | ✅ |
| Cuts in progress listed on the home screen; reopening a file continues its cut (draft keyed by path, size and modification time, so a changed file starts over); long press removes one, with *Undo* | ✅ |
| *Append file*: asks how the file joins: added to the cut (same kind only: videos with videos, animations with animations), or *Combine* side by side or one after another; a way that can't be done is greyed out with the reason | ◐ question not checked on a device |

### Editing

| Feature | Status |
| --- | --- |
| Filmstrip timeline under a fixed playhead, blocks drawn over it, zoom from "whole cut fits" down to one thumbnail per frame | ✅ |
| Frame-exact preview (one ExoPlayer for video, the app's own decoders for animations) | ◐ exact seeking not checked on a device |
| Split, remove / restore a block, remove before / after the playhead, mark in / out and remove the range, merge with next | ✅ |
| Drag a block edge, snapping to scene boundaries, the playhead and keyframes | ✅ |
| Reorder blocks: drag handle in the scenes grid, `Alt` + `←` / `→`, *Move block earlier / later* in ⋮ | ✅ |
| Undo / redo (200 steps; one edge drag is one step) | ✅ |
| *Play*, *Play result* (removed blocks skipped), loop the selected block | ✅ |
| *Hide removed*: the timeline shows removed blocks as stubs | ✅ |
| Long press near a boundary on the timeline, then drag, moves it without selecting a block first | ◐ not checked on a device |
| Settings screen from home and the editor's ⋮: scenes, saving, timeline | ◐ not checked on a device |
| *Duplicate block* (⋮, right-click menu, `Ctrl` + `D`); playhead, selection and tiles tell the copies apart | ◐ not checked on a device |

### Scenes

| Feature | Status |
| --- | --- |
| Scene detection from 64×64 grey frames: hard cuts, blank and static groups, long groups divided evenly (static and blank stay whole) | ✅ |
| Sensitivity, *Longest group* and *Shortest group* (sliders with *Off*) regroup at once, without decoding again; a boundary you placed never moves | ✅ |
| *Auto*: Longest and Shortest group from the open file's scene lengths | ✅ |
| Analysis runs in the background with progress, cached per file; videos over 10 minutes wait for *Find scenes* | ✅ |
| Scenes grid (panel or sheet): tiles with first / middle / last frame, tap removes, long press loops, *Select* for several | ✅ |
| Scenes grid *Select*: *Split…* into equal parts, *Unite* picked neighbours | ◐ not checked on a device |
| *Best loop*: the selected block's borders move to where its end jumps back to its start most smoothly | ◐ not checked on a device |
| *Remove all static*, *Remove all blank* | ✅ |
| *Dataset clips*: fixed windows (121 frames at 24 fps) between cuts, static ones and leftovers removed, at most 3 per file | ◐ not checked on a device |

### Saving

| Feature | Status |
| --- | --- |
| Saved next to the source as `name.cut.ext` (`name.cut-2.ext`, … when taken), written to `.part` first and renamed when complete; a `.part` left by a killed app is deleted on the next start | ✅ |
| Saved files are added to MediaStore at once, so galleries see them | ✅ |
| Video, *Exact*: cuts at the chosen frames, re-encoded with Media3 Transformer at the source's bitrate; *Quality*: same as source, higher, smaller | ◐ mkv / avi / ts input, audio at cut points and HDR not checked |
| *Without sound* | ✅ |
| Video, *No quality loss*: cuts move to keyframes and the streams are copied; when that isn't possible the app says so and offers *Exact* | ◐ not checked on a device |
| GIF, WebP and APNG writers: kept frames copied byte for byte, the frame after a cut composed into a full frame | ◐ output not checked in browsers and the Android decoder |
| *Smooth seams of duplicated blocks* (animations): the picture difference across a jump next to a copy is faded over up to 8 frames each side | ◐ output not checked on a device |
| *Smooth seams* for videos saved *Exact*: a GL effect per clip | ◐ not checked on a device (orientation of the difference, rotated videos, frame times per clip) |
| *Each kept block as its own file* (`name.cut-01.ext`, …) | ✅ |
| *Replace original*: the original goes to the trash for 7 days, with *Undo*, and *Restore* on the home screen | ✅ |
| Saves run in a foreground service with a progress notification and *Cancel*; the screen stays on while the app is in front | ◐ not checked on a device |
| APNG with 16-bit or sub-byte samples where a frame must be composed | ❌ refused with a message (can't be cut without loss) |

### Screens and input

| Feature | Status |
| --- | --- |
| Phone: preview, transport, timeline, action bar within thumb reach; scenes as a sheet | ✅ |
| Landscape, Chromebook and DeX windows: preview left, scenes panel right | ✅ |
| Tall tablet: scenes panel under the preview | ✅ |
| Foldable half open (tabletop): preview above the hinge, controls below | ◐ not checked on a device |
| Keyboard shortcuts; mouse wheel zoom and scroll, hover time and right-click block menu on the timeline | ✅ |
| Crash screen (from Media Viewer): the report, *Reset settings and clear cache*, *Clear cache only*, *Restart*, *Copy details* | ✅ |
| Android TV: launcher banner, D-pad, long press on the centre key or the Menu key opens ⋮, focus rings | ◐ focus after ⋮ and dialogs not checked |

### Desktop (Linux)

The editor, the scenes, Combine and the settings are the Android app's, from `:shared`. What the desktop does its own way:

| Feature | Status |
| --- | --- |
| Videos through ffmpeg and ffprobe on the `PATH`: frame table, analysis, preview with sound; without ffmpeg the home screen says so and animations still open | ✅ |
| *Open a file*, *Combine files*, files dropped on the window (one opens, several go to *Combine*, on the editor the append question), *Open with* from the file manager (several files go to *Combine*; with the app already open, the files go to its window), listed as a video editor | ◐ drag and drop and *Open with* not checked on a desktop |
| Saves through ffmpeg: *Exact* (HEVC for an HEVC source when libx265 is there, as on Android; else H.264), *No quality loss* (stream copy), *Without sound*, *Smooth seams*, *Each kept block as its own file* | ✅ checked against the source files |
| HDR kept as 10-bit HEVC when every clip has the same transfer; otherwise tone-mapped to SDR, and the message says which | ✅ |
| A failed save offers *Save exact* or *Save without sound*, as on Android | ◐ buttons not checked on a desktop |
| *Replace original*: the original goes to the FreeDesktop.org trash of its own disk; *Replaced originals* on the home screen for 7 days, with *Restore* | ◐ list and *Restore* not checked on a desktop |
| Cuts in progress with their folder, *Forget* with *Undo*; cuts made from several files reopen | ✅ |
| Closing during a save asks *Close when done* or *Stop and close*; `.part` files of a killed save are deleted at the next start | ◐ question not checked on a desktop |
| Save progress in the window title; the computer doesn't sleep during a save (`systemd-inhibit`) | ◐ not checked on a desktop |
| Crash screen with the Android one's buttons; the restart opens no files | ◐ buttons not checked on a desktop |
| Frame cache pruned at start (90 days) | ✅ |
