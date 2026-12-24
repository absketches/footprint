# Footprint

Find the files taking up space on your computer and decide what to keep. Footprint shows how much disk space your files use and when they were last modified. **You stay in control.** Footprint never moves or deletes your files.

[Watch the 15-second demo](assets/explore.mp4) · [Time tiles](assets/time.png) · [Time list](assets/time-list.png) · [Browse by file type](assets/file-types.png)

![Footprint showing Pictures as the largest folder in a sample scan, with its size and largest items alongside the map](assets/space.png)

## Get Footprint

Look for your system and processor on [GitHub Releases](https://github.com/absketches/footprint/releases). If no downloads are listed yet, the first release is still in development. Each package includes Java.

| System | Choose | Open after downloading |
| --- | --- | --- |
| macOS | `macos-arm64` for Apple silicon or `macos-x64` for Intel | Double-click the tar.gz file, move **Footprint.app** to Applications and open it in Finder. |
| Windows | `windows-x64` or `windows-arm64` | Choose **Extract All** on the ZIP, then run `Footprint\Footprint.exe`. |
| Linux | `linux-x64` or `linux-arm64` | Extract the tar.gz file and run `./Footprint/bin/Footprint`. |

macOS may block the app because it isn’t notarized. Windows support is experimental. Linux needs GTK 3 and X11 or XWayland, plus `xdg-utils` for **Show in folder**.

## Find files worth reviewing

Choose **Explore demo** to try Footprint with sample files, or choose a local folder such as **Downloads**.

1. **Start with Space.** Larger tiles use more disk space. Double-click a folder to explore it instantly, or switch to the list to see even the smallest items.
2. **Narrow the results.** Select **Archives** and set the size filter to **At least 100 MB** to find large ZIP files. Search names and paths with **⌘F** on Mac or **Ctrl+F** on Windows and Linux. Searches and filters cover the entire scan.
3. **Check the dates.** With a file type selected, **Space** lists the largest files first and **Time** lists the oldest first. Clear the search and filters to browse the open folder by age in **Time**. Expand a group to see equal-sized tiles, or switch to the list to compare modification times and sizes side by side.
4. **Check the location.** Right-click a result and choose **Show in folder** on Windows or Linux to open its containing folder. On macOS, **Show in Finder** selects the item. You can also [copy the full path or just the name](assets/item-actions.png).
5. **Decide what to keep.** Move or delete files in your file manager. Choose **Rescan** to refresh the original folder. Footprint keeps your search and filters and clears the previous selection.

## What the numbers mean

**Size on disk** is the space your filesystem reports as allocated to files in the chosen folder. A virtual disk might have a file size of 100 GB while using only 8 GB on disk. Footprint would count 8 GB. The volume figures in the footer cover the whole drive.

- **Partial scan** means some items were inaccessible or their disk usage was unknown. Select the warning to see examples. Try a smaller local folder if a scan runs out of memory.
- **Excluded** lists symbolic links and special files that Footprint skips. The views show files with a positive measured allocation and count hard-linked data once. Shared blocks and filesystem snapshots can reduce the space you recover by deleting a file.

Footprint works offline. It reads file metadata, keeps the scan in memory and discards it when you return home or quit.

[Report a problem](https://github.com/absketches/footprint/issues) · [Apache 2.0 license](LICENSE)
