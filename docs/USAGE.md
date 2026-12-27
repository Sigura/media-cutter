[← README](../README.md)

# 2. Using the app

## Home screen

*Open a file* picks a video, GIF, WebP or APNG; *Settings* opens the settings (below). Below it, *Cuts in progress* lists the files you have started cutting, newest first; tap one to continue, long press to remove it (the message offers *Undo*). *Replaced originals* lists the files that *Replace original* moved to the trash; each stays 7 days and *Restore* brings it back (as `name.original.ext` when the cut now has its name). On first start the app asks for access to all files, because it saves the cut next to the source.

Files also open from other apps: *Open with* or *Edit* a video or GIF, *Edit* a WebP or PNG, or *Share* one or more files to Media Cutter. Sharing several videos opens the first and appends the rest. A file the app can't reach by path (a picker or cloud file) is copied first, with progress and *Stop*; its cut is saved to `Movies/MediaCutter` or `Pictures/MediaCutter` and isn't kept under *Cuts in progress*. When another app asked for an edit, the saved file goes back to it and the editor closes.

## Editor

From top to bottom: the file name with *Find scenes* (or the analysis progress) and *Scenes*, the preview, the transport row, the timeline, and the action bar.

- **Timeline.** The filmstrip scrolls under a playhead fixed in the centre. Drag to scrub; tap a block to select it, double tap to remove or restore it. Drag near an edge of the selected block to move that edge, or long press near any boundary and drag it; it snaps to scene boundaries, the playhead and keyframes. Pinch to zoom. With a mouse: the wheel steps, `Ctrl` + wheel zooms, hovering shows the time under the pointer, and a right click opens that block's menu.
- **Transport.** Frame back / forward (hold to repeat), *Play* / *Pause*, *Play result* (skips removed blocks), *Loop the selected block*, and the time and frame number. *Pause* stops whichever playback is running. At the end of the cut, *Play* and *Play result* start over from the beginning.
- **Action bar.** *Split*, *Remove* / *Restore*, *Remove before*, *Remove after*, *Undo*, *Redo*, and ⋮.
- **⋮ menu.** *Save…*, *Mark in*, *Mark out*, *Remove range*, *Merge with next*, *Move block earlier* / *later*, *Duplicate block*, *Append file…*, *Remove all static*, *Remove all blank*, *Find scenes*, *Dataset clips…* (videos), *Settings…*, *No quality loss* (videos) and *Hide removed*.

Removed blocks stay on the timeline, dimmed; *Hide removed* shrinks them to stubs so the strip shows the result. *Duplicate block* puts a copy of the selected block right after it, for example to play a stretch twice; the copy is a block like any other. *Duplicate…* adds several copies at once: set *Copies*, or tap *At least* ±1 s to get as many copies as it takes for the block to play that long. *Best loop* (in ⋮ and the right-click menu) moves the borders of the selected block and its copies to the frames where the jump from its end back to its start shows least. It looks up to 1 s from each border (in *No quality loss*, the 5 nearest keyframes) and compares 5 frames across the jump, so motion lines up too. The block keeps at least half its length, neighbours that go on in the file give or take the frames, and the dialog shows the seam difference before and after. *Undo* puts the borders back.

### Scenes

The app looks for scene changes in the background and splits the cut at them. Blank stretches (nearly black or white) and static ones get a badge, and a group longer than *Longest group* (5 s by default) is divided evenly; static and blank groups stay whole. A group shorter than *Shortest group* (off by default) joins the neighbour it differs from least. Videos longer than 10 minutes are analysed only when you tap *Find scenes*. Changing these settings regroups at once; boundaries you placed yourself never move.

*Scenes* shows the blocks as tiles (first, middle and last frame, length, badge): in a panel beside or under the preview on large screens, in a sheet over the preview on phones. Tap a tile to remove or restore it, long press to play it in a loop, tap its time to jump the timeline there, and drag its handle to move the block: the other tiles make room, and a dashed slot shows where it lands. *Select* works on several blocks at once: *Remove* and *Restore*, *Split…* cuts each picked block into 2–50 equal parts (at keyframes in *No quality loss*) whose borders you can then drag on the timeline, and *Unite* joins picked neighbours that go on in the same file. *All* / *None* picks every block or clears the pick. The tiles and the timeline show the same blocks, so every change shows in both.

### Dataset clips

*Dataset clips…* in ⋮ turns a video into fixed-length training clips, picked the way `make_clips.py` picks them. Between scene cuts and black or white frames, windows of 121 frames at 24 fps (5.04 s) are packed from the start of each stretch. What is left over, stretches shorter than a window, and windows where almost nothing moves (median frame difference under 0.4) are removed. At most 3 windows per file are kept, evenly spread. *Frames* (in steps of 8, since the model wants 8k + 1) and *Per file* (*All*, or a number) are in the dialog; *Apply* replaces the cut, and *Undo* brings the old one back; after that, a new value applies at once, and *Save clips…* opens *Save* with *Each kept block as its own file* ticked. Windows go by time, so a 30 fps video gives 151-frame windows that are 121 frames once resampled to 24 fps. The whole file must be analysed first (*Find scenes*).

### Settings

From home or from ⋮ in the editor:

- **Scenes.** *Scene sensitivity* (fewer or more scenes), *Longest group* and *Shortest group*: sliders whose first position is *Off*. With a file open, *Auto* picks both from its scenes (see below) and says how many scenes it went by, and the screen shows how many blocks the cut has.
- **Saving videos.** *Exact* or *No quality loss*, and for *Exact* the *Quality*.
- **Timeline.** *Hide removed*.

*Auto* needs the scene analysis of at least part of the file. It takes the lengths of the ordinary groups between hard cuts (not blank or static) and their median m: *Longest group* = 2 × m, between 2 and 30 s; *Shortest group* = m / 4, at most 2 s and a third of *Longest*, *Off* under 0.3 s. A file without cuts gets *Longest* = its length / 12 and no *Shortest*. *Longest* is raised so a file gives at most 200 blocks. Both land on the nearest slider position.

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
| `Ctrl` + `D` | Duplicate the selected block |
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
- **Smooth seams of duplicated blocks** (animations, and videos saved *Exact*; on by default): shown when the cut jumps into or out of a duplicated block. Up to 8 frames on each side of such a jump are shifted towards each other so the two ends meet in the middle instead of jumping. A jump whose two end frames differ a lot (a mean of 20 or more on 0–255) is left as it is, and so are other cuts and the loop back to the first frame.
- **Replace original**: the original goes to the trash for 7 days; the message after the save has *Undo*, and the home screen has *Restore*.

Animations are saved in their own format: GIF as GIF, WebP as WebP, APNG as APNG. Kept frames are copied as they are; only the frame after each cut is redrawn.

The cut is written as `name.cut.ext` next to the first file (`name.cut-2.ext`, … if that exists). Progress shows at the bottom of the screen, over the editor and the home screen, and in a notification, both with *Cancel*. You can go on editing, open another file or leave the app while it saves; the screen stays on while the app is in front.

## Desktop

The desktop app works like the Android app on a wide screen: same editor, keys, scenes, settings and save options. The differences:

- **Opening.** *Open a file* or *Combine files* on the home screen, a file dropped on the window, or *Open with Media Cutter* in the file manager. One file opens in the editor; several go to *Combine*. Files dropped on the editor get the same question as *Append file*: add them to the cut, or combine them with it. Running `/opt/media-cutter/bin/media-cutter file…` does the same as a drop.
- **Videos** need ffmpeg (`sudo apt install ffmpeg`). Without it the home screen says so, and only GIF, WebP and APNG open.
- **Saving.** The cut is written next to the source, as on Android. While a save runs, the window title shows its progress ("Saving clip.mp4 42 %"), also with the window minimised, and the computer doesn't go to sleep. Closing the window then asks whether to close when the save is done or to stop it; a stopped save leaves no file. *Exact* saves of HDR videos stay HDR as HEVC when libx265 is there and every joined file has the same transfer; otherwise they become SDR, and the message after the save says which.
- **Replace original** moves the original to the trash of the disk it is on (the file manager's trash shows it). *Replaced originals* on the home screen lists it for 7 days with *Restore*.
- **When it crashes**, the app starts again on a crash screen with the report and the same buttons as on Android. The restart opens no file, so a file that crashes the app isn't opened again.

The desktop keeps its cuts in progress, the list of replaced originals and crash reports in `~/.local/share/media-cutter`, the frame cache in `~/.cache/media-cutter` (or under `$XDG_DATA_HOME` and `$XDG_CACHE_HOME`), and its settings in the Java preferences (`~/.java/.userPrefs/media-cutter`).
