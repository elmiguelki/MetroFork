# DJ

The DJ tile in Speed Dial on Android's Home, next to the dice, starts an endless queue made of short blocks. While a session plays, the tile and the DJ button in the player are highlighted and open a menu to change the mood, ask for something or turn the DJ off. Holding the tile opens the menu at any time. `DjPlanner` in the shared code decides what comes next, and `AndroidDjSession` keeps the queue filled.

## Blocks

A block has up to five songs with one theme: favorites, songs the listener used to play, new songs, one artist, one decade, or a mood that YouTube Music offers for the radio of a favorite. A session opens with favorites. The same theme does not come twice in a row unless nothing else is available.

- The themes that need no radio come from play counts and likes on the device, so an empty library cannot start a session.
- A song, or another version of it, does not come back until the planner runs out of songs.
- Songs heard recently are less likely, using the same recency as [shuffle](shuffle.md).
- Skipping a song in its first 30 seconds makes its artist less likely. Changing the mood does the same for the theme that was playing. Both last for the session only.
- Hidden and blocked songs are never offered.

The next block is planned as soon as the current one is queued and is added when two songs are left. The DJ replaces autoplay and suggestions for its queue, whatever the autoplay setting is, and stops adding songs while repeat is on. If a radio does not answer within eight seconds, the DJ uses only the themes that need no radio for a minute. It pauses planning without a connection, while following another device, and for Listen Together guests.

## Requests

"Ask the DJ" in the menu takes a request by keyboard or voice, such as an artist, a song, a genre or a mood. It works with no listening history and starts a session if none is running. `DjRequestFinder` turns the text into songs:

1. With "AI for the DJ" on, the service selected for AI lyrics translation names songs. Only names for which YouTube Music has a matching song count, and at least three must match.
2. Otherwise YouTube Music's search decides. A song named in the request plays first, followed by its radio. An artist's name plays that artist. Anything else plays the first fitting playlist, featured ones before those of the community. When no result shares even three letters in a row with the request, the DJ says that it found nothing.

A request lasts for up to three blocks, then the DJ returns to its own themes. "Change the mood" ends it early. Songs that already played in the session may come back in the first block.

## Turning it off

"Turn off the DJ" makes the session an ordinary queue. The current song and the ones already queued keep playing, and autoplay takes over from there if it is on. Songs added by hand do not end a session.

## Mix

The queue uses `DJ_QUEUE_ORIGIN` where a mixed playlist would use its id. The origin is saved with the queue, so a session continues after a restart, although what it learned from skips is lost. Eight candidates are picked for each block, `smartMixOrder` sorts them behind the previous song, and the first five are queued. Their audio is analyzed in the background like that of a mixed playlist. Songs that have no analysis yet go last, so the first blocks blend less well than later ones.

"Mix in DJ sessions" in the playback settings turns blending off without changing the songs.

## Voice

"DJ voice" in the playback settings is off by default. `AndroidDjHost` presents each block over the start of its first song, with the text-to-speech engine and voice chosen in the system settings. `setSpeechGain` lowers the music to 30% while the voice talks. Pausing or changing the song stops it. If the engine stops answering or its voice is broken, the DJ restarts it and then tries other installed voices for the same language. It is silent while casting or following another device, because the voice only exists on the phone.

The words come from one of two places:

- **App strings.** The `dj_say_*` strings are read with the voice for `dj_speech_language`, which each translation sets to its own code. Until a language translates them, they are read in English with an English voice.
- **AI.** With "AI for the DJ" on, the service selected for AI lyrics translation writes the line in the app's language. It sends the block's theme and the titles, artists and years of its songs and of the song before them. The request starts when the block is queued. If there is no answer about twelve seconds into the song, the DJ uses the app strings.

## Limits

Sessions play only on Android phones and tablets. The [watch app](wear-os.md) can start the phone's DJ, change the mood and send it a request, but it does not play a session itself. Desktop and iOS do not have the DJ.
