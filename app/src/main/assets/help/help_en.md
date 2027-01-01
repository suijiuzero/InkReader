# Ink Reader — User Guide

For version 1.20.4. Reading works offline without an account or ads. A paired Windows computer on your trusted LAN can optionally provide speech.

PDF scans, textless vector pages and pages with images that cannot be decoded separately use the full page image. Tap to enlarge. Ordinary text pages still reflow. Full-page images do not create OCR or searchable text. Reimport the original PDF if an older book contains only image placeholder text.

Contents and chapter management remember each chapter's furthest reading position independently. Skipped chapters remain unread. Read chapters turn grey; partly read chapters also show their percentage. Completed chapters have no percentage and stay completed when revisited. The current chapter position marker remains visible. Older versions can migrate only the last known chapter position. Editing chapter content or splitting it again starts new records for changed chapters; undo and full backups preserve the corresponding records.

Returning from a book or a child page restores the previous scroll position, including Settings after opening this guide. Grid and list views remember separate positions. Returning to search keeps the query and result position; closing search and opening it again starts fresh.

## Shelf home

Continue reading restores your latest book position; the book stays on the shelf or in its group. The card is hidden without reading history. Beside My library, choose Recently read, Recently imported, By title or By progress; a check marks the selection. Grid/list switching stays at the top, with reading-state and group filters below.

The bottom-right + opens New book, Import and Wi-Fi transfer; tap outside or press Back to close it. Group covers adapt to book count and theme.

Once Continue reading has collapsed and the shelf heading and filters sit beneath the top bar, a right-edge handle appears while a scrollable shelf moves or the handle is dragged, then fades when stopped. Its track starts below the filters and works in grid/list. It also works without a resume card; short, non-scrollable shelves have no handle.

## Our own heading model (experimental)

Enable Ink Reader model assistance for smart import or resplitting of a single TXT. This classifier is trained from project labels and runs locally. It does not upload book text or automatically train on private books.

Extra suggestions do not split the book automatically. Open full-book review, inspect the unchecked model suggestions in context, select the boundaries you accept, apply changes, and then confirm import/resplitting. Up to 200 suggestions per file; batch import does not expose this switch. False positives and misses remain possible; scores are not calibrated accuracy probabilities.


## Unnumbered Chinese titles (TXT, optional)

Enable “Detect unnumbered Chinese titles” in smart import or resplitting for Chinese story and essay collections. It uses short isolated headings, blank lines, body length and group evidence. It is off by default; existing numbered headings take priority, and mixed arbitrary titles are not inferred. Review the preview or full-book correction view before confirming; inferred titles have a separate reason and can be removed or added manually. Single stories, very short bodies, poems, foreign-language-only titles and headings without blank lines may be missed. Ordinary prose can also resemble a heading, so this is a layout inference rather than a semantic guarantee.


## Expanded recognition and saved corrections

More native chapter labels and Unicode decimal digits are supported. Bare numerals require a consecutive, spaced series with sufficient body text. Mid-book style changes use neighboring numbers; combined chapters such as 1–2 use their full number range. Source titles remain unchanged.

After unchecking a boundary for one TXT, enable Remember this book’s chapter adjustments. Resplit can reuse, disable or forget them. Exact title and nearby text must still match; changed or ambiguous matches are skipped, and other books are unaffected. Whole-book review pages through all boundaries and can remember up to 10,000 explicit changes.

TXT preview, separate import, merge, append, custom rules and large-book resplit use disk indexes. Complete source bytes are validated before cache reuse. Files over 200 MiB or indexes over 500,000 lines are rejected. Resplit needs temporary storage and bounds annotation endpoints; non-TXT parsing and very large single chapters can still be memory-limited.

## Quick start

- Tap + → Import on the shelf, add a book folder, then tap files in your preferred order.
- Each selected file shows its import position. Expand Expected import order to move, remove or clear files.
- Continue import, choose separate books or one merged book, and check both file order and chapter splitting.
- Tap a cover to read. Tap the middle of the page to show or hide the reader bars.


## Wi-Fi transfer

Connect phone and computer to the same trusted Wi-Fi. Open shelf + → Wi-Fi transfer → Start service, then open the full token URL shown on the phone in a computer browser (port 8790, including /t/token). Upload files, return to the phone, review pending files and tap the import button to choose book mode, order and splitting. Uploading alone does not add a book to the shelf.

Each service session gets a new token; closing the panel stops it. Traffic is HTTP without TLS. Uploads allow 1 GiB per file, but book parsing still has its 200 MiB limit and other budgets. Pending files are cache, may be reclaimed by Android, and files older than 48 hours are cleaned when opening the panel; keep originals elsewhere.

## Encoding and recognition details

In import confirmation, open Recognition details. TXT detection compares UTF, GB18030, Big5, Shift-JIS (Windows-31J) and EUC-JP. If uncertain or garbled, import one TXT at a time, choose a text encoding and check the excerpt. Changing encoding clears boundary edits.

Details show number-gap recovery, volume styles, contents matching, possible missing chapters and size-based splitting. For a single TXT, the inline view shows 40 items; whole-book review can search and edit all boundaries. Unchecking keeps the heading and text inside surrounding content. Multi-file details refer to the first file; import it alone to edit. Only the first five files are inspected; remaining counts are estimates.


## Folder home and multiple folders

The * button opens the file picker's Folder home, which is separate from the book shelf. Add several authorized folders and select across them; going back to Folder home keeps your selected files and their order.

Android asks for folder read access. On Android 11 and later, choose a book subfolder inside Downloads if the system refuses access to the Downloads root.

Hold a folder card on Folder home to enter multiple selection, select all, cancel or remove shortcuts. Removing a shortcut does not delete source files. The optional checkbox also deselects files from those folders; it is off by default.

Inside a directory, tap a subfolder to enter it. Holding a subfolder does nothing. The top-right System picker remains available.

## Hold a file for batch selection

- Select from that file to the end, or backward to the start.
- Select all visible files in display order or reverse order.
- Choose a second file to select an inclusive range, following the direction from the starting file to the ending file.

Only matching files in the current folder are included. The current search filter and display order apply; subfolders are excluded. Already selected files keep their positions and new files are appended without duplicates. Cancel makes no selection changes.

## File order and chapter splitting

- Selection order preserves the expected order and skips filename/chapter-number reordering. Appended files go after existing chapters.
- Smart sorting uses recognized filename numbers and related metadata. Chapter management also offers automatic sorting.
- Changing the browser's display sort does not reorder files already selected.
- For scattered files without numbers or headings, choose Merge into one book, One chapter per file and Selection order.
- Recognition includes CJK and English numbering, volumes and special headings such as 最终章（上） and extras. Gap recovery searches only between neighboring headings; missing source chapters are never invented.
- If automatic splitting is unsuitable, try strict headings, numbered headings, fixed length or a custom prefix/regex and inspect the preview.


## Chapter recognition and re-splitting in 1.18.0

- Smart recognition combines filenames and body structure to distinguish single chapters, volumes and multi-chapter files. Zero numbering and some coherent long-title, sequel and after-story patterns are supported. Preview is optional: starting directly still uses the selected rules. Extract ordinary ZIP archives before selecting supported book files.
- Extras, prologues and afterwords retain relationships with neighboring chapters; existing volumes sort separately. Use Selection order when the exact chosen sequence matters.
- Duplicate headings separated by image objects, contents entries and closing markers are handled conservatively to avoid empty pseudo-chapters. Closing labels and object markers can remain in the body. Sentence-ending titles and fractional Chinese acts (such as 第1.5幕) require sequence and body evidence; ambiguous prose still needs review.
- Before re-splitting in chapter management, review mode, encoding, saved manual corrections and preview, and make a full backup for important books. Undo last chapter operation retains one snapshot per book and also replaces later edits to that book.
- Updating does not silently reorder existing books or invent missing text. EPUB navigation-node counts need not equal exported TXT chapter counts: front matter and volume labels can become body text. Check titles, body and order together.

## Supported formats

TXT supports common UTF-8/BOM, GBK/GB18030 and UTF-16 encodings. DOCX extracts text and heading styles; convert old DOC files first. Markdown preserves supported text formatting. HTML/HTM/XHTML extracts text without running scripts or loading remote images. EPUB follows its spine reading order.

PDF extracts text and embedded images; image-only scanned pages are viewable without OCR. Complex columns, tables and original layouts may need manual checking. Sources over 200 MiB are rejected; smaller complex or damaged documents can also exceed practical limits.

## Reading and layout

Swipe or tap page edges in paging mode, or scroll continuously across chapters. Tap the center to show or hide controls; Contents includes Chapters and Notes.

The whole-book slider previews the target chapter and page within it; release to navigate. Previous/Next chapter still go to chapter starts. While total page counting is incomplete, the app shows a calculating status and resolves the target from its within-chapter position. Font, margin or screen-size changes update pagination and page numbers.

Long-press to extend a text selection, highlight, bookmark or annotate. Pull down a page to tag it in paging mode; volume-key paging is optional. Shelf Settings and reader Settings share global typography, spacing, margins, brightness, theme, reading mode and animation. Backgrounds have separate per-book/global settings.

## Auto page turn

- Tap the center of the reading area to show the controls, then tap **Auto page turn** above the progress slider. The gear opens **Auto page turn settings**. Set an interval of **3–60 seconds** and choose **5, 10, 15, 30, 45, 60, or 90 minutes** before stopping, or choose **No timer**.
- The controls close when auto page turn starts, and the reading header stays visible. A line moves down the page, lightly shading everything above it, including the header. Pages turn with your current setting for slide, cover, fold, or no animation. Scroll mode advances by about one screen. Auto page turn pauses while the app is in the background.
- Tap **Auto page turn ⌃** in the center of the footer to adjust the timing or select **Stop auto page turn**. The page count and reading percentage are on the left, and the time and battery level are on the right.
- The phone's status bar hides while you read. It stays visible on the library, settings, and chapter management screens.

## Read-aloud and computer voices

Tap Read aloud to start on the current page. Long-press it to choose whether to start from the current page or chapter beginning and adjust rate, pitch and sleep timer. The reset icons beside the rate and pitch values restore each independently to 1.0. Phone TTS depends on installed engines and language data.

- Start the Windows voice bridge and keep both devices on a reachable trusted LAN: shared Wi-Fi or a phone-hosted hotspot joined by the PC. Enter the 16-character pairing code under 电脑语音 (computer voice) on first pairing.
- Network, hotspot, IP and VPN changes trigger automatic reconnection to the same paired PC. If discovery fails, open 电脑连接 (computer connection), enter the PC's WLAN IPv4 from ipconfig, and select 更新电脑地址 (update address); no unpairing is needed. 测试连接 tests connectivity; 试听语音 plays a preview through the phone's media output.
- A VPN must allow LAN access; guest/hotspot isolation cannot be bypassed. Use a reachable trusted network and do not disable firewall protections. For the new proof-based discovery, update both the phone and PC service, pause listening and reopen the original PC launcher normally.
- Open the reading model picker in voice settings. Choose explicit Phone system TTS (keeps the existing pairing and PC voice settings, but uses the phone), Auto, Xiaoxiao, Nanami or separately configured Xiaoxiao (cloud) and save; cancelling keeps the old choice.
- Opening Base reading models synchronizes the paired PC’s authenticated catalog and refreshes it while open. New PC-side models arrive without an app update. An offline catalog shows the last synchronized entries; unavailable selections fall back safely. Phone system TTS remains built in and works without a PC or network. Basic-only models (such as Jingjing) keep multi-voice preferences for later, without running both engines concurrently. Preview first if loading is slow.
- Auto uses Xiaoxiao for Chinese/English and prefers Nanami for Japanese. Nanami must be installed on the computer. Japanese written entirely in kanji may need manual Nanami selection.
- Preview uses the new model immediately. Stop and restart existing listening to apply a changed model; pause listening before previewing.
- If the PC is unavailable, the app attempts phone TTS and reconnects at a sentence boundary when the PC is reachable. If the required phone language is unavailable too, listening pauses with a message. Keep the PC awake, signed in and reachable.
- The player identifies the actual audio that starts. PC single-voice fallback while neural audio prepares is different from phone TTS. Paginated listening splits at known real page boundaries, uses actual phone-TTS range callbacks and actual PC segment starts rather than guessed word timings. Manual browsing pauses following; Return to reading restores it.
- The floating player moves above visible reader controls without resizing the text page.

Only the current sentence and the next prefetched sentence are sent to the paired PC. LAN traffic uses HTTP without TLS encryption. Use a trusted network. Voice pairing credentials are excluded from system backup. Some computer-voice controls currently retain Chinese labels.


## Optional Xiaoxiao cloud voice

The model picker also offers Xiaoxiao (cloud). Configure the Azure Speech key and region on the PC's local voice page, then save this model on the phone and test it. Stop and restart current read-aloud to apply the model.

Local Xiaoxiao/Nanami need installed PC voices. The cloud option needs PC Internet access and sends the current and next prefetched sentence to configured Azure Speech. Configure its key on the PC, not in the phone's pairing-code box. The phone–PC connection remains pairing-protected LAN HTTP without TLS; use a trusted network.

## Management, search and export

Shelf groups and title/author search are supported. Each book belongs to at most one group. Chapter management supports adding, editing, moving, merging, splitting, deleting, sorting, re-splitting and appending files; review the target and preview before confirming.

Inside a group, touch and hold a book to start selecting. Tap “Move to Another Group,” then “New group.” Enter a name and tap “Create” to move the selected books into the new group.

In chapter management, Auto-sort chapters compares full chapter numbers within each existing volume. Extras, prologues, afterwords and confirmed unnumbered chapters retain relationships with neighboring chapters. Annotations and reading position follow their chapters.

The editor autosaves after about 1.2 seconds of inactivity and waits for a save before returning. Forcibly killing the process immediately after typing can lose the latest unsaved input.

Full-text search navigates to matches; large-book parsing and counting take time. Export a book or chapter as TXT, EPUB, DOCX or PDF. TXT uses UTF-8 BOM + CRLF and image placeholders; the other formats retain illustrations. Reading exports exclude private notes, bookmarks and progress. Use a full library backup for recovery.

## Troubleshooting and data

Reauthorize expired folders. Removing a shortcut keeps existing read grants. For unexpected order, inspect the expected sequence and Selection order separately from splitting mode. For Japanese speech, install/select Nanami or phone Japanese TTS data.

Inspect per-file import failures and your shelf before retrying: earlier completed imports can remain after interruption. System backup/device transfer may include books, notes, progress and covers. Uninstalling or clearing app data removes the local library; export important content first.

The full manual and changelog are in the GitHub repository at docs/使用说明.md and CHANGELOG.md. Emulator and selected phone checks do not cover every document, device or background policy.


## Whole-book correction and recovery (1.14.0)

A single TXT import and existing-book resplit can open Whole-book chapter review. Search headings/numbers, browse batches or enter #source-line to inspect context and add missed boundaries. Up to 10,000 explicit choices can be remembered. Apply validates the complete source again; reopen review after source changes.

TXT preview, merge, append, custom rules and large-book resplit use disk ranges. Pause an import and resume from the shelf; completed files are kept and skipped. Finishing the task keeps imported content. Moved sources or expired grants show errors. Append and resplit progress also offer cancellation; already committed changes remain.

## Full backup and chapter undo

Settings can create an .inkbackup with text, styles, annotations, progress, covers, groups, recognition memory and reading settings. Save it outside app storage. Restore adds copies and restores reading settings; originals remain, and repeated restore creates duplicates. PC pairing, directory grants and active import jobs are excluded.

Chapter management can undo the latest merge, split or whole-book resplit, restoring the complete pre-operation state including replacement of later edits. One snapshot per book survives restart; failed or cancelled operations preserve the previous snapshot. Text export does not replace full backup.

Search retains exact case-insensitive substring matching and rebuilds damaged caches. Page counts depend on text, styles and layout. Very large single chapters and non-TXT parsing can still be memory-limited. Large-book resplit also requires temporary disk space and has source, line and annotation-endpoint budgets.

Some system file pickers append .zip when saving; restore still accepts the backup.


## Audit fixes in 1.14.1

Resuming after an earlier file failed restores the selected source order. Failed append keeps an existing empty book. Highlights and notes crossing a split retain a fragment on both sides, with the original ID kept on the first fragment. Empty-chapter merge keeps bookmarks and progress within bounds. Text, styles and correction memory recover valid backups left by interrupted writes.

## Local experience log

Settings offers an optional local log, off by default. It keeps up to 200 loading, pagination, layout and rendering measurements without book titles, text, queries or pairing details. Nothing is uploaded automatically. Export JSON or clear it manually. System cache cleanup may remove the log; frame summaries are limited measurements.

## Illustrations, background import and export formats

- Run in background hides the import dialog. The compact shelf progress can reopen it or pause the job. It does not prevent Android from killing the app; recovery skips completed files and may restart the unfinished file.
- DOCX, EPUB and embedded HTML images are displayed with the text. Text PDFs retain extracted pictures; image-only scanned PDFs can be viewed as page images without OCR. Tap to enlarge and pinch to zoom in either reading mode.
- In the image viewer, swipe left for the next image or right for the previous one. The counter shows your place in the chapter. Navigation crosses chapters and skips chapters without images, stopping at the book boundaries. The back arrow returns to the current image in the text. Double-tap to zoom or reset, drag while zoomed, or save the image.
- Embedded PNG, JPEG, GIF (static first frame), WebP and BMP are supported within resource budgets. External images are not downloaded. Complex tables, columns and original layouts are not reproduced exactly; Markdown still uses image placeholders.
- DOCX body styles are distinguished from headings even when style IDs are numeric. Single-file chapters keep the original paragraph stream. Nearby duplicate chapter headings in TXT are coalesced, retaining the fuller title; distinct parts, volume resets and intervening prose remain protected.
- Whole-book and single-chapter export offers TXT, EPUB, DOCX and PDF. TXT is UTF-8 BOM/CRLF with image placeholders. The other formats retain illustrations and chapter headings; EPUB has a table of contents, DOCX is editable and PDF has fixed pages. Files are newly laid out, not copies of the source layout. Export can be cancelled; large PDFs need additional time and storage.
- Export uses a temporary snapshot so later edits do not change it. It attempts to save in Downloads and also offers sharing. Reading exports exclude bookmarks, notes and progress. Complete backups include illustrations and require a current app to restore the new image-capable format.

## Generated cover designs

Default covers offer twelve offline designs: classic, modern, minimal, cosmic, ink landscape, vintage, moonlit sea, bamboo breeze, floral letter, geometry, future passage and snowy pines. Open chapter management → Design default cover, preview a style, choose one of four palettes or shuffle, then save.

Designs remain stable after renaming, theme changes and backup restore; adding styles does not change older books automatically. Imported image covers stay unchanged; restore the default cover before editing its design. New backups include cover designs; older backups remain supported.

## Reading backgrounds

Tap Theme in the reading toolbar to expand colors and backgrounds above the five bottom actions. Tap Collapse, the text or Back to close it. Colors use the existing global themes. Backgrounds cover only the reading page, including its header and footer; the shelf, settings and text layout remain unchanged.

Choose solid or eight offline textures. Opacity ranges from 0–100%, initially 25%. Theme changes retain your background and tint built-in textures for light/dark themes. Custom JPG, PNG and WebP images retain their colors; select one from the system image/file picker (up to 24 MB, 32 saved images), drag and pinch to crop, and adjust blur. Images are copied into private app storage and included with settings in full backups. Deleting the original file does not remove the background.

Changes apply to this book. Set as global makes the current background the default and lets this book follow it; other book overrides remain. Follow global clears this book’s override. Solid restores the current theme’s plain reading background. Deleting a custom image resets all backgrounds using it to solid.

In scrolling mode the background stays fixed in the viewport. Slide, cover and fold move it with the page, including automatic turns. Narration highlights remain visible. Background changes do not repaginate or move your reading position. New backups require the updated app; older backups remain supported.
## Additions in 1.18.1

Balanced decorations such as ===第一章 标题=== can be recognized as chapter headings. DOCX chapters with missing heading styles can be completed from existing styled headings, a continuous number sequence and body evidence; review the preview. Unreliable TXT title prefixes such as divider lines fall back to the filename, preserving the body instead of naming the book after a divider.

## Library and layout tools

Separate imports clean titles and authors. Review likely title matches, compare chapter titles and text with existing books, or skip individual files. Merged source files are exempt. In book details you can review cleanup suggestions before saving.

Choose Custom order in the sorting menu to drag and pin books and groups in a three-column grid. Tap a group to arrange its books, then save all changes together. Double-tap images to zoom, fit long images to width or browse all illustrations. Original opens the stored image in a system viewer.

Use Fonts and presets under reading settings to preview and apply TTF or OTF files. Save layouts by name. Reusing a name updates it. Library backups include imported fonts, presets and the listening background. Only back up fonts you may copy. Restore with version 1.20.4 or later. Restored presets replace those with matching names.
