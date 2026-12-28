# Wear OS

`wearApp` is the watch app. It plays on its own and keeps playlists offline, while the phone app stays the owner of the library and the account. It needs Wear OS 3 (API 30) or later.

## Link between phone and watch

Both apps talk over the Wear Data Layer. Google Play services only links two apps that have the **same application ID and the same signing certificate**, so keep `applicationId` equal in both `build.gradle.kts` files and sign both with the same keystore. The FOSS flavor contains no Play services and therefore has no watch support.

The messages are defined in `com.metrolist.shared.wear.WearProtocol`. Every operation opens one `ChannelClient` channel:

| Channel | Purpose |
| --- | --- |
| `/metrolist/v1/sync` | The watch sends its known revision and queued edits. The phone applies the edits and answers with their outcomes, plus the library if it changed. |
| `/metrolist/v1/song` | The phone sends the audio of one song, from its own storage when it has it. |
| `/metrolist/v1/remote` | The watch shows and controls the phone's player for as long as the channel is open. `ShowQueue` adds the current song and the next 99 to the states, and the phone sends them again only when they change. `deviceName` names another device that plays instead of the phone, and the volume is then that device's. |
| `/metrolist/v1/player` | The phone shows and controls what the watch plays by itself. The watch keeps the channel open while it plays and for up to ten minutes after a pause, as long as its player exists, and sends a state only when something changes, because the phone counts the position on. `MoveToPhone` makes the watch hand its queue over. |

Before it opens the remote channel, the watch sends the message `/metrolist/remote-open`. `WearRemoteHoldService` answers it by keeping the phone app awake until the channel closes. With Spotify Connect on, the phone sends its first state once it knows what Spotify plays, so the first commands do not reach its own player instead.

`ShowDevices` adds the phone, the other Spotify devices and the cast receivers to the states of the remote channel, and `PlayOn` moves the music to one of them or to the watch.

To play on the watch, the phone sends the message `/metrolist/play` with up to 100 songs and the position. It first opens the watch app with the link `<package name>://player`, because Wear OS only lets an open app start playback and ask for headphones. The music goes on where it was until the watch reports that it plays.

The system's panel for choosing headphones closes the app for a moment. `PlaybackClient` therefore keeps the player for two minutes after the app closes, so the music can start once they are chosen.

A `WearableListenerService` handles its events one at a time. On the phone, `WearTransferService` answers `sync` and `song`, which can take many seconds, and `WearDataLayerService` answers the other two. In a single service, the phone would only notice that the watch plays after sending it the whole song.

`ActivePlayer` decides what the watch shows as playing: its own player while that plays, otherwise what the phone reports in `/metrolist/now-playing`. That includes Spotify on another device. When both are paused, the last one that played or that was chosen stays.

The phone asks for the version of the watch app with the request `/metrolist/app-version`. Watch apps that answer it have the capability `metrolist_watch_version`. The phone treats a watch without it, up to 14.2.1-4, as outdated.

When its library changes, the phone writes the data item `/metrolist/library-changed`, which wakes the watch to sync. `/metrolist/now-playing` holds the song that plays on the phone, so `PhonePlayback` knows it without opening a channel.

Account cookies never leave the phone. The watch uses YouTube anonymously, and everything that needs an account goes through an edit that the phone applies.

## Opening the controls

The remote control opens from the app. Metrolist adds no shortcut to the watch face while the phone plays, because the system already shows its own and the two would sit side by side.

The system's own controls open from the app list, the watch face and gestures. Wear OS 7 defines `REMOTE_MEDIA_ACTIVITY` for replacing them per app, and `MainActivity` declares it, but a Galaxy Watch8 with Wear OS 7 did not use it in December 2026. It opens its own controls there.

## Playing a song that was found

While the watch or the phone plays, tapping a search result opens its options instead of replacing the queue. "Play next" and "Add to queue" then appear once for each device that applies. Each request to the phone uses its own channel and waits until the phone confirms it.

## Edits made on the watch

An edit shows at once and stays queued in `LibraryStore` until the phone reports it as applied or rejected. Edits have unique IDs and the phone remembers their outcomes, so a lost answer does not apply an edit twice. A playlist created on the watch has a temporary ID starting with `watch:` until the phone returns the real one.

## Audio

`SongFetcher` loads from YouTube when the watch has Wi-Fi or mobile data, and from the phone when its only network is the phone's Bluetooth proxy. If the first source fails before sending anything, it tries the other. Wear OS has no WebView, so the watch cannot create PO tokens. Streams that need one come from the phone.

Kept playlists live in `files/downloads`; `OfflineStore` deletes files that no kept playlist contains any more. Other played songs stay in a 200 MB cache.

## DJ

The watch's DJ screen controls the [DJ](dj.md) on the phone over the remote channel. Requests are typed or spoken with the watch's own text input. The phone finds the songs outside the channel, so it finishes even if the watch turns its screen off, and reports progress and failures in `WearRemoteState.dj`. While a session plays, the remote control shows the DJ's buttons in place of shuffle and repeat.

## System media controls

Wear OS shows the watch's own media session and also mirrors the active sessions of the phone. To keep one player there, `PlaybackService` stops its paused player while the phone plays. Otherwise it does so a minute after the pause, once the app is closed. Also, the phone's session for what the watch plays is never active.

The play button of both players takes the primary one-handed gesture of Wear OS 7, a double pinch. It does nothing on watches that do not pass their gestures on to apps.

## Smart shuffle

The remote control's shuffle button runs the phone's own [smart shuffle](shuffle.md#smart-shuffle). For its own queue the watch uses the same `SmartShuffleRecommender` and the same places for the suggestions. `SmartShuffle` appends them to the player's timeline and sets a shuffle order that puts one after every third song. Radio queues, queues of 15 songs or fewer and a watch without a connection only have plain shuffle. Turning shuffle off or starting another queue removes the suggestions.

The watch requests radios anonymously, without the phone's listening history, blocked artists or rejected suggestions.

## Releases

The phone app looks for updates in this fork's GitHub releases. It only finds a release that follows these names:

1. Set `appVersion` in `gradle.properties` to the Metrolist version and the fork's own release number, such as `14.2.1-2`.
2. Tag the commit `wear-<appVersion>`.
3. Name the phone APK `metrolist-fork-<appVersion>-phone.apk`. Name the watch APK `metrolist-fork-<appVersion>-wearOs.apk`.
4. Publish it as a normal release. Drafts and prereleases are not offered.

Sign every release with the same keystore. The watch app does not update itself. When the phone app opens and a watch in reach has an older version, `WatchUpdatePrompt` offers to update it, once for each pair of versions.

The releases are in `elmiguelki/MetroFork`. Up to 14.2.1-4 the repository was called `Metrolist` and the files `metrolist-wear-<appVersion>-movil.apk` and `-reloj.apk`. Those versions do not find the files with the new names, so they need one update by hand.

## Installing from the phone

Settings > Integrations > Watch app installs the `-wearOs.apk` of the phone's own version, or the newest one if that version is not published. Android only lets another device install apps through debugging, so `WatchDebugConnection` finds wireless debugging with mDNS and pairs with the code that the watch shows.

`WatchInstaller` searches only while the page is open. It connects by itself to watches that it was connected to before, which it keeps in `watch-debugging.json`, and to other devices only when the user taps them. It accepts only devices whose `ro.build.characteristics` contains `watch`. For the phone's own version it reads the release's `SHA256SUMS.txt`, so every release needs that file. It asks the GitHub API only for the newest release, because GitHub allows 60 anonymous API requests per hour for a whole network. The download has to match the published digest, and in release builds the phone app's own signature.

The debugging key stays in `noBackupFilesDir`. [libadb-android](https://github.com/MuntashirAkon/libadb-android) speaks the protocol and needs its own Conscrypt, because Android does not offer apps the TLS key export that pairing uses. The FOSS flavor has neither.
