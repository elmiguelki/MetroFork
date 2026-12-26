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

## Voice

"DJ voice" in the playback settings is off by default. `AndroidDjHost` presents each block over the start of its first song, with the text-to-speech engine and voice chosen in the system settings. `setSpeechGain` lowers the music to 30% while the voice talks. Pausing or changing the song stops it. It is silent while casting or following another device, because the voice only exists on the phone.

The words come from one of two places:

- **App strings.** The `dj_say_*` strings are read with the voice for `dj_speech_language`, which each translation sets to its own code. Until a language translates them, they are read in English with an English voice.
- **AI commentary.** This separate setting asks the service selected for AI translation of lyrics to write the line in the app's language. It sends the block's theme and the titles, artists and years of its songs and of the song before them. The request starts when the block is queued. If there is no answer about twelve seconds into the song, the DJ uses the app strings.

## Limits

Sessions start only on Android phones and tablets. Desktop, iOS and the watch app do not have the DJ.
