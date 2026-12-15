[← README](../README.md)

# 2. Using the app

## Home screen

*Open a file* picks a video, GIF, WebP or APNG. Below it, *Cuts in progress* lists the files you have started cutting, newest first; tap one to continue, long press to remove it (the message offers *Undo*). *Replaced originals* lists the files that *Replace original* moved to the trash; each stays 7 days and *Restore* brings it back (as `name.original.ext` when the cut now has its name). On first start the app asks for access to all files, because it saves the cut next to the source.

Files also open from other apps: *Open with* or *Edit* a video or GIF, *Edit* a WebP or PNG, or *Share* one or more files to Media Cutter. Sharing several videos opens the first and appends the rest. A file the app can't reach by path (a picker or cloud file) is copied first, with progress and *Stop*; its cut is saved to `Movies/MediaCutter` or `Pictures/MediaCutter` and isn't kept under *Cuts in progress*. When another app asked for an edit, the saved file goes back to it and the editor closes.

## Editor

From top to bottom: the file name with *Find scenes* (or the analysis progress) and *Scenes*, the preview, the transport row, the timeline, and the action bar.

- **Timeline.** The filmstrip scrolls under a playhead fixed in the centre. Drag to scrub; tap a block to select it, double tap to remove or restore it. Drag near an edge of the selected block to move that edge; it snaps to scene boundaries, the playhead and keyframes. Pinch to zoom. With a mouse: the wheel steps, `Ctrl` + wheel zooms, hovering shows the time under the pointer, and a right click opens that block's menu.
- **Transport.** Frame back / forward (hold to repeat), *Play* / *Pause*, *Play result* (skips removed blocks), *Loop the selected block*, and the time and frame number. *Pause* stops whichever playback is running. At the end of the cut, *Play* and *Play result* start over from the beginning.
- **Action bar.** *Split*, *Remove* / *Restore*, *Remove before*, *Remove after*, *Undo*, *Redo*, and ⋮.
- **⋮ menu.** *Save…*, *Mark in*, *Mark out*, *Remove range*, *Merge with next*, *Move block earlier* / *later*, *Append file…*, *Remove all static*, *Remove all blank*, *Find scenes*, *Sensitivity…*, *Longest group* (off, or a length in seconds), *No quality loss* (videos) and *Hide removed*.

Removed blocks stay on the timeline, dimmed; *Hide removed* shrinks them to stubs so the strip shows the result.

### Scenes

The app looks for scene changes in the background and splits the cut at them. Blank stretches (nearly black or white) and static ones get a badge, and a group longer than *Longest group* (5 s by default) is divided evenly; static and blank groups stay whole. Videos longer than 10 minutes are analysed only when you tap *Find scenes*. *Sensitivity…* moves between fewer and more scenes and regroups at once; boundaries you placed yourself never move.

*Scenes* shows the blocks as tiles (first, middle and last frame, length, badge): in a panel beside or under the preview on large screens, in a sheet over the preview on phones. Tap a tile to remove or restore it, long press to play it in a loop, tap its time to jump the timeline there, and drag its handle to move the block. *Select* removes or restores several at once; *All* / *None* picks every block or clears the pick.

### Keys

The keys work while the editor itself has focus. `Tab` moves into the buttons; `Esc` comes back.

| Key | Action |
| --- | --- |
| `Space`, media play / pause | Play / pause |
| `←` / `→` | One frame back / forward |
| `Shift` + `←` / `→`, `J` | One second back / forward (`J`: back) |
| `Alt` + `←` / `→` | Move the selected block earlier / later |
| `↑` / `↓` | Previous / next block boundary |
| `Home` / `End` | Start / end |
| `L` | Play |
| `K` | Stop playing |
| `S` | Split at the playhead |
| `Delete`, `Backspace`, `Enter` | Remove / restore the selected block |
| `I` / `O` | Mark in / out |
| `+` / `-` | Zoom the timeline in / out |
| `Ctrl` + `Z`, `Ctrl` + `Shift` + `Z` / `Ctrl` + `Y` | Undo, redo |
| `Ctrl` + `S` | Save… |
| `Menu` | ⋮ |

### Android TV

The D-pad steps frames (`←` / `→`) and jumps between boundaries (`↑` / `↓`). The centre key removes or restores the selected block; a long press on it, or the remote's Menu key, opens ⋮, which holds *Save…*, *Play*, *Split*, *Undo* and *Redo* as well.

### Layouts

| Screen | Layout |
| --- | --- |
| Phone, portrait | Preview, then the controls; *Scenes* opens a sheet |
| Landscape, Chromebook, DeX | Preview on the left, scenes panel on the right |
| Tall tablet | Scenes panel under the preview |
| Foldable half open, hinge across the screen | Preview above the hinge; transport, timeline and action bar below |

## Saving

*Save…* (or `Ctrl` + `S`) shows the new file's name and length.

- **Exact** (videos): cuts at the frames you chose; the video is re-encoded to `.mp4` at the source's bitrate. *Quality* sets it higher (×1.5) or smaller (×0.5). An HDR video on a device that can't encode HDR is saved as SDR, and the message says so.
- **No quality loss** (videos): the streams are copied, so each kept part starts at the first keyframe inside it and ends at its last frame (with B-frames, before its last keyframe). Cuts only move inward: up to one keyframe interval (often 1–2 s) of kept video can go, nothing removed comes back. If the video can't be cut that way, the app says so and offers *Exact*.
- **Each kept block as its own file**: one file per kept block, `name.cut-01.ext`, `name.cut-02.ext`, ….
- **Without sound** (videos with sound): the result has no sound track. When a save fails on sound the device can't decode (AC-3, DTS, …), the message offers *Save without sound*.
- **Replace original**: the original goes to the trash for 7 days; the message after the save has *Undo*, and the home screen has *Restore*.

Animations are saved in their own format: GIF as GIF, WebP as WebP, APNG as APNG. Kept frames are copied as they are; only the frame after each cut is redrawn.

The cut is written as `name.cut.ext` next to the first file (`name.cut-2.ext`, … if that exists). Progress shows at the bottom of the screen, over the editor and the home screen, and in a notification, both with *Cancel*. You can go on editing, open another file or leave the app while it saves; the screen stays on while the app is in front.
