# Audilege

Version 0.4.78 · Open a podcast episode to see the feed description under **About this episode**. Audilege shows any AI summary supplied by your server separately. Tap a web link to open it or an underlined timestamp to play from that point. The app updates notes for existing downloads when it refreshes the catalog, without downloading audio again or changing your listening position.

Version 0.4.77 · Open Audiobook equalizer in the player to adjust volume leveling. Gentle preserves emphasis, Balanced softens large volume changes, and Night mode offers the strongest correction. Off is the default. The app remembers your choice separately from the tone preset and applies it to streams, downloads and AirPlay. You can switch while listening without restarting the chapter or modifying the audio files.

Version 0.4.76 · Choose from eight accent options in Settings → Appearance. Lavender identifies read-along editions, blue audiobooks, mint e-books and apricot podcasts. Mixed shelves align titles while keeping each cover’s proportions. Up Next shows the position of each title. Tap the number to reorder or remove it, or press and hold to drag. In landscape the player puts artwork beside the controls.

Version 0.4.75 · The yearly statistics calendar now shows one month per row. Tap a day to see its date and activity time. The sync indicator stays in the toolbar while the statistics refresh.

Version 0.4.74 · Continue listening opens the player at your saved position. Press Play to resume. Chapters advance automatically within a book. Playback stops at the end of the last chapter, leaving the other titles in Up Next for you to choose. Returning from the mini-player keeps the current playback state. Use Server 0.4.45 for the matching web controls and progress checks.

Version 0.4.73 lets you restart a finished book or choose a chapter, sort a series in either direction and return from a search or series to the previous shelf. If a server title fails to open, retry the same title or use an available offline copy. With Server 0.4.44, catalog pages share a consistent snapshot.

Audilege is an Android reader and audiobook player for [Audilege Server](https://github.com/yourneeds-app/audilege-server), its only officially supported server. Stream books from your server, read along with synchronized text highlighting, and resume from the same passage on another device.

[Download the latest Android release](https://github.com/yourneeds-app/audilege/releases/latest)

Home shows your most recent title with its cover, progress and last reading or listening mode. Swipe the in-progress shelf to resume up to twelve more titles. Up Next remembers your choice of a cover grid or a list with thumbnails. The Library tab opens the full shelf.

## Getting started

- Select a word or passage in the reader to look up a word, highlight text or add a note. German definitions and the German–English and English–German dictionaries are included for offline use. The dictionary links inflected forms to headwords. In read-along mode closing the lookup resumes audio if it was playing. Open the reader tools to edit or export your annotations. Audilege Server 0.4.35 or later shares them with the web reader.
- The listening controls remember speed per book or podcast show. The listening history on this device records manual jumps and sleep timer positions. Podcast options include skipping a show's intro. Subscribed episodes with publisher-supplied chapters or transcripts show these in the player. Timed entries can be selected to seek.
- Android Auto provides **Continue listening**, **Downloads** and **Up next** through your selected profile. Downloads remain playable offline. A paired vehicle or compatible head unit is required to use its display.

- In **Read** mode, the arrows, a horizontal swipe or a tap near either edge turn one screen-sized page. Tap the chapter and page number to open the contents. **Aa** lets you switch to scrolling.
- When your Audilege Server library contains podcast episodes, open **Podcasts** in the library or drawer. Select a show to see its episodes with the most recent first.
- Open **Downloads** to read saved episode descriptions offline. The app keeps the latest description and optional summary with the downloaded edition, even if the episode drops out of the feed. A catalog refresh updates these notes when your server supplies them. The original audio stays untouched. Removing the download also removes its offline notes. Timestamps at the start of a line become links when the episode supplies chapter durations and the timestamp falls inside the recording.
- If the server is temporarily unreachable when you open episode details, Audilege uses the downloaded copy when available. For an episode still listed in your library without a local download, the app can show a saved description. Choose **Retry** to connect again for playback.

- Open **Categories → Discover** to browse all titles, or select an available media category. Use **Sort** to change the order. Server and profile selection is at the bottom of the drawer, above Settings.
- The yearly statistics include a daily activity calendar. Short words without individual timestamps are highlighted alongside a timed word in the same marked sentence when the EPUB provides word spans.

- Under **Profile & server → Add profile**, enter your Audilege Server address and sign in with your server username and password. If you already have a profile, keep using it after the update. Audilege stores session tokens in encrypted storage.
- While reading along, open **Read-along settings → Highlight text** to choose **Word**, **Phrase** or **Sentence**. Word-level timing comes from the book's audio overlays. Audilege remembers your preference.

- Swipe through the in-progress titles on **Home** and tap a book to resume at its saved position. Browse the full library as a cover grid or a list, or search by title or author. On wide screens, the library and book details appear side by side.
- Choose **Read**, **Listen**, or **Read along** on the book details screen. Audilege editions with synchronized narration offer all three modes. Use **Save offline** to keep a copy under **Downloads**.
- Tap the page to show the controls. Under **Aa**, adjust the font, size, line spacing, margins, paper color, and read-along highlighting. Use the table of contents, search, and bookmarks to move between passages.
- In **Listen**, tap **Home**, **Library**, or **Downloads** to browse while audio continues in the mini-player. Tap its cover or title to reopen the player at the current position. The back arrow returns to the screen you opened the player from.
- In **Listen**, use the chapter controls, time jumps, playback speed, and sleep timer. Audilege skips text-only sections during playback. The mini-player, connected headphones, and Android media controls can also control playback.
- When streaming to the phone or Bluetooth, Audilege aims to keep five minutes of listening time ahead, including upcoming tracks. The temporary buffer uses memory and is released when playback is closed. Available network bandwidth and device memory can limit the reserve.
- Audilege remembers where you paused or stopped listening on this device. In **Settings → Playback**, choose whether to jump back 5, 10, 15, or 30 seconds when you resume. The default is **Off**.
- Open **Audiobook equalizer** from the player menu while listening or reading along, or from **Settings → Playback**. Try **Clear voice** for a muffled recording, **Warm voice** for a thin voice, or **Gentle treble** for sharp S sounds. Under **Fine-tune**, adjust bass, voice presence, and treble by up to 6 dB each. Changes apply as you listen and are saved on the device. **Off** plays the original sound. The player uses the available Android audio effects for local output and Bluetooth, and processes AirPlay audio before sending it to the receiver.
- While Audilege is in the foreground, its volume buttons show a short in-app card with the current output, volume bar and percentage. Phone/Bluetooth volume uses the Android media stream; an active AirPlay connection controls that receiver. Open **Audio output** for a slider for the current output. In-app changes do not request the Android volume panel. Background and lock-screen controls keep using the existing Android media session. The volume card follows the current player theme and respects longer accessibility display times.
- Open **Settings** from the menu to choose English or German, adjust the theme and accent color, enable cover-based colors, and manage update checks.
- **Profile & server** in the menu shows the selected profile name. Open it or the **Profile** tab to see clearly separated cards with server addresses, account type and the currently selected profile first. Matching profile names and usernames are shown once. Each card offers editing and switching; imported books remain available under **On this device**. Settings stays at the bottom of the menu.
- **Statistics** opens your current activity year. Choose an activity and a period. Tap a bar to see its recorded time. Streaks count days with recorded activity in your account's timezone. A streak that reached yesterday can continue today.

- To remove a saved login from this device, open **Profile & server → Remove profile** and confirm. This also deletes the book copies held under that profile on this device. Removing the active profile switches the library to **On this device**. Your server account and the server’s library remain available.

### Activity statistics

Statistics show the history confirmed by your selected Audilege Server account. Reading, listening and text-to-speech sessions appear separately. A title contributes to the account history when it is linked to a server edition.

The app queues new activity on the device until the server confirms receipt. Reading time counts while a ready page is visible and focused, up to five minutes after the last interaction. Audio time excludes pauses, buffering and seeks. Your reading position syncs separately, so a jump to another chapter does not add listening time.

Calendar days follow the account timezone, including sessions that span midnight. The period summary shows active titles and days for the selected activity. Your profile totals show completed books and current and longest streaks across the account.

## Updates

When updating **from 0.4.50 or earlier to 0.4.51**, open the official release on the phone, download `Audilege-0.4.51-release.apk`, open it and choose **Update** in the Android installer. Leave Audilege installed so your profiles, settings and offline library carry over. This one-time step is needed because 0.4.50's built-in updater expects the original signing certificate. Android 9 and later can verify the transition to Audilege's dedicated release key. [Download 0.4.51](https://github.com/yourneeds-app/audilege/releases/tag/v0.4.51)

For subsequent updates, choose **Settings → App updates → Download and install update**. Audilege checks the downloaded APK and opens the Android installation confirmation. Android may ask for permission the first time you install an update through Audilege.

If Google Play Protect blocks the APK, dismiss the warning and keep your current installation. Google assesses each APK independently of Android's signing-key checks. [Google Play Protect guidance](https://developers.google.com/android/play-protect/warning-dev-guidance)

## Server profiles and EPUB support

Audilege signs in to the server address saved in your profile. If a book has several editions, the reader prefers an EPUB with synchronized narration. HTTPS is the default. You can enable local HTTP for individual profiles. Previously saved OPDS profiles can still browse their catalog and open their downloads.

Audilege supports DRM-free EPUBs with XHTML text and optional EPUB 3 media overlays. Highlighting follows the timing marks in each edition. Reading and listening positions sync per account and edition. Audilege stores pending changes locally and lets you choose which position to keep when devices report conflicting changes. Android provides background playback through the media service. Fixed-layout EPUBs use the standard reader view.

Android builds chapter indexes on demand inside the current profile. One index holds audio timings, another maps narration anchors to EPUB text locations and sentence groups. The reader validates the indexed resources when reopening an edition and rebuilds stale or damaged indexes from the EPUB. For streams, validation can require fetching the XML again.

The read-along view applies the reading style during loading for supported XHTML headers. In scrolling mode the WebView can defer layout of offscreen paragraphs in long sequences. Original text anchors remain available for navigation and highlighting. Paginated mode uses full paragraph layout to calculate page boundaries.

## AirPlay 2

In **Listen**, tap the audio output icon and select a compatible AirPlay 2 receiver on the same Wi-Fi network. Audilege sends audio from your server or an offline copy to the receiver.

On Android 11 and later, available receivers also appear in the Audilege media card's output picker. The card can switch devices and adjust volume during a listening session. Availability on the lock screen and in Quick Settings depends on the Android device.

Audilege estimates the current listening position from the stream and its buffering delay. When you switch from AirPlay to **Read** or **Read along**, Audilege pauses playback and opens the corresponding passage. A lost connection also pauses playback. Use the same Audilege Server account on each device to sync your position. The audio output picker includes the sender's license notices.

## Build and test

Open the project in Android Studio with JDK 17 or 21, Android SDK 35, and Gradle 8.14.

```sh
gradle testDebugUnitTest assembleDebug lintDebug
node --test app/src/test/js/reader-pages.test.js
```

- [Audilege Server setup and user guide](https://github.com/yourneeds-app/audilege-server)
- [EPUB 3.3 specification](https://www.w3.org/TR/epub-33/)
- [Android media routing documentation](https://developer.android.com/media/routing)
- [Build and release instructions](RELEASING.md)

### Earlier releases

- **0.2.1 (build 4)** keeps audio continuous between successive timing marks in the same track. Highlighting follows playback time and clears between word marks.
- **0.2.0 (build 3)** passed the APK build, eight unit tests, and Android lint. It uses the same package ID and signing certificate as FolioCue 0.1.1.
- **0.1.0** passed APK and signature verification. Android lint reported 19 warnings and zero errors. Four parser tests passed. The parser loaded 58,199 timing marks from *Krummer Hund* and 306,375 from the collected *Hunger Games* edition.
