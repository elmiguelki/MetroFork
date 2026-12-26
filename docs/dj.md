# DJ

The DJ card on Android's Home starts an endless queue made of short blocks. `DjPlanner` in the shared code decides what comes next, and `AndroidDjSession` keeps the queue filled.

## Blocks

A block has up to five songs with one theme: favorites, songs the listener used to play, new songs, one artist, one decade, or a mood that YouTube Music offers for the radio of a favorite. A session opens with favorites. The same theme does not come twice in a row unless nothing else is available.

- The themes that need no radio come from play counts and likes on the device, so an empty library cannot start a session.
- A song, or another version of it, does not come back until the planner runs out of songs.
- Songs heard recently are less likely, using the same recency as [shuffle](shuffle.md).
- Skipping a song in its first 30 seconds makes its artist less likely. Changing the mood does the same for the theme that was playing. Both last for the session only.
- Hidden and blocked songs are never offered.

The next block is planned as soon as the current one is queued and is added when two songs are left. The DJ replaces autoplay and suggestions for its queue, whatever the autoplay setting is, and stops adding songs while repeat is on. It pauses planning without a connection, while following another device, and for Listen Together guests.

## Mix

The queue uses `DJ_QUEUE_ORIGIN` where a mixed playlist would use its id. The origin is saved with the queue, so a session continues after a restart, although what it learned from skips is lost. Eight candidates are picked for each block, `smartMixOrder` sorts them behind the previous song, and the first five are queued. Their audio is analyzed in the background like that of a mixed playlist. Songs that have no analysis yet go last, so the first blocks blend less well than later ones.

"Mix in DJ sessions" in the playback settings turns blending off without changing the songs.

## Limits

Sessions start only on Android phones and tablets. Desktop, iOS and the watch app do not have the DJ.
