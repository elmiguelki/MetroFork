# Wear OS

`wearApp` is the watch app. It plays on its own and keeps playlists offline, while the phone app stays the owner of the library and the account. It needs Wear OS 3 (API 30) or later.

## Link between phone and watch

Both apps talk over the Wear Data Layer. Google Play services only links two apps that have the **same application ID and the same signing certificate**, so keep `applicationId` equal in both `build.gradle.kts` files and sign both with the same keystore. The FOSS flavor contains no Play services and therefore has no watch support.

The messages are defined in `com.metrolist.shared.wear.WearProtocol`. Every operation opens one `ChannelClient` channel:

| Channel | Purpose |
| --- | --- |
| `/metrolist/v1/sync` | The watch sends its known revision and queued edits. The phone applies the edits and answers with their outcomes, plus the library if it changed. |
| `/metrolist/v1/song` | The phone sends the audio of one song, from its own storage when it has it. |
| `/metrolist/v1/remote` | The watch shows and controls the phone's player for as long as the channel is open. |

When its library changes, the phone writes the data item `/metrolist/library-changed`, which wakes the watch to sync.

Account cookies never leave the phone. The watch uses YouTube anonymously, and everything that needs an account goes through an edit that the phone applies.

## Edits made on the watch

An edit shows at once and stays queued in `LibraryStore` until the phone reports it as applied or rejected. Edits have unique IDs and the phone remembers their outcomes, so a lost answer does not apply an edit twice. A playlist created on the watch has a temporary ID starting with `watch:` until the phone returns the real one.

## Audio

`SongFetcher` loads from YouTube when the watch has Wi-Fi or mobile data, and from the phone when its only network is the phone's Bluetooth proxy. If the first source fails before sending anything, it tries the other. Wear OS has no WebView, so the watch cannot create PO tokens. Streams that need one come from the phone.

Kept playlists live in `files/downloads`; `OfflineStore` deletes files that no kept playlist contains any more. Other played songs stay in a 200 MB cache.

## DJ

The watch's DJ screen controls the [DJ](dj.md) on the phone over the remote channel. Requests are typed or spoken with the watch's own text input. The phone finds the songs outside the channel, so it finishes even if the watch turns its screen off, and reports progress and failures in `WearRemoteState.dj`. While a session plays, the remote control shows the DJ's buttons in place of shuffle and repeat.

## Smart shuffle

The remote control's shuffle button runs the phone's own [smart shuffle](shuffle.md#smart-shuffle). For its own queue the watch uses the same `SmartShuffleRecommender` and the same places for the suggestions. `SmartShuffle` appends them to the player's timeline and sets a shuffle order that puts one after every third song. Radio queues, queues of 15 songs or fewer and a watch without a connection only have plain shuffle. Turning shuffle off or starting another queue removes the suggestions.

The watch requests radios anonymously, without the phone's listening history, blocked artists or rejected suggestions.

## Releases

The phone app looks for updates in this fork's GitHub releases. It only finds a release that follows these names:

1. Set `appVersion` in `gradle.properties` to the Metrolist version and the fork's own release number, such as `14.2.1-2`.
2. Tag the commit `wear-<appVersion>`.
3. Name the phone APK `metrolist-wear-<appVersion>-movil.apk`. Name the watch APK `metrolist-wear-<appVersion>-reloj.apk`.
4. Publish it as a normal release. Drafts and prereleases are not offered.

Sign every release with the same keystore. The watch app does not update itself, so install its APK by hand.
