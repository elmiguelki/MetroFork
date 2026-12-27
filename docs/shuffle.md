# Shuffle

`MusicQueue` shuffles for every platform. Android also has smart shuffle.

## Fewer repeats

`freshestShuffle` in [ShuffleOrder.kt](../shared/src/commonMain/kotlin/com/metrolist/shared/playback/ShuffleOrder.kt) draws up to 50 orders and keeps the one with the lowest penalty. Every order comes from `spreadShuffled`, which keeps songs of the same artist or album apart. Queues of more than 400 songs get fewer orders, because the queue shuffles on the main thread. Each song adds `recency × (1 − position / size)`, so a song heard recently costs more the earlier it comes up. Recency is 1 for a song that just played and halves every three days. Songs without history add nothing, so an unplayed queue gets the first order.

`SongMetadataState` publishes the last play of each song to `ListeningRecency`, because the queue shuffles synchronously. The **Fewer repeats** setting (`fewerShuffleRepeats`, on by default) turns this off.

This follows [Spotify's description of Fewer Repeats](https://engineering.atspotify.com/2025/11/shuffle-making-random-feel-more-human): several random sequences, scored by how recently and how early each song plays. Spotify does not publish the number of sequences, the weights or the time window. Those values are ours.

## Smart shuffle

On Android and [on the watch](wear-os.md#smart-shuffle) the shuffle button moves through off, shuffle and smart shuffle. Smart shuffle needs a queue with more than 15 of the listener's own songs, a connection, and local playback control. Radio queues, Device Connect followers and Listen Together guests skip it. The **Smart shuffle** setting (`smartShuffleAvailable`) removes it from the button.

- `smartShuffleSlots` puts one suggestion after every third song, as [Spotify does](https://newsroom.spotify.com/2023-03-08/smart-shuffle-new-life-spotify-playlists/).
- `AndroidQueueCoordinator` fills the next 30 songs, so ten suggestions at first, and adds more when five places are empty. A failed or empty round is retried with the next song.
- `SmartShuffleRecommender` requests the YouTube Music radio of up to three upcoming songs per round. A song scores higher when several radios contain it and when it is near the top, and lower when the listener played it recently or it is a music video. Other versions of queued songs and videos that are not official are left out. It draws from twice as many songs as needed, one per artist first. Spotify does not publish how it ranks suggestions, so this ranking is ours.
- Suggestions carry `QUEUE_SOURCE_SMART_SHUFFLE` and a marker in the queue. They never change the playlist. In a [mixed playlist](playback.md#player-during-mix) they blend like the listener's own songs. Turning shuffle off removes the ones that have not played. Suggestions already in a saved queue turn smart shuffle back on after a restart.
- Removing a suggestion from the queue stores it in `rejectedSmartSuggestionsJson` (the last 500), so it is not suggested again. Undoing the removal clears it.
