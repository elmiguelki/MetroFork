# Spotify Connect

An optional integration, off by default, that makes the phone one of the devices of the user's Spotify account. It uses the private API that Spotify's own apps use to see each other, which Spotify's terms do not allow. The setting warns about that before it turns on.

`SpotifyConnect` holds the connection, `SpotifyConnectProtocol` reads and writes its messages, and `AndroidSpotifyConnect` joins both to the player. It never reports a play, so nothing reaches the account's listening history.

## Metrolist in Spotify

While Metrolist plays, it reports the song, position and state to Spotify, if Spotify has the song. Other Spotify apps then show it and can pause, skip and seek. When another device takes over:

1. The local player pauses, and the phone reports itself inactive with `devices/<id>/inactive`. An empty player state instead would also clear the one of the device that took over.
2. Some devices start the song at its beginning. `keepPosition` compares their position with the last one from here and seeks when it finds that.

## Spotify in Metrolist

`AndroidSpotifyConnect` is an `OtherDevicePlayer`, and so is `WatchPlayer` for what the watch plays by itself. `OtherDevices` picks one of them for the player to show, and prefers one that is playing. It picks none while this phone plays, casts, follows another Metrolist device or is in a Listen Together room. Spotify's playback also disappears ten minutes after it paused.

`PlayerConnection` presents that playback in place of the local player. Its public flows are `PresentedFlow`s, which switch between the two, and its controls go to the other device. Its private flows and `localPlayback` always describe the local player. Whatever reports or records local playback has to read those, or it would report the other device's song as played here.

The other device appears as a `CastState` with `CastProtocol.SPOTIFY` or `METROLIST`, so the player and the device menu treat it like a cast receiver. The menu lists the account's other Spotify devices, and this phone while another device plays.

`findSong` looks the track up on YouTube Music, because likes, lyrics and playlists need a song from there. Without a match the song keeps an id that starts with `spotify:`, and `SongItem.isOnlyOnSpotify` is true.

`OtherDeviceService` shows the media notification and keeps the connection alive in the background. Its media session has a remote volume, so the volume of the system's media controls, on the phone and on a watch, changes the other device's.

Commands run one at a time and in order. Only the newest volume is sent. A command waits a few seconds for a lost connection, and is repeated once unless it skips a song. Every ping expects an answer, because Android can suspend the app and leave a connection that looks open.

## While Metrolist is closed

Android suspends a closed app and only lets `OtherDeviceService` start while the app is open. "Detect Spotify in the background" is off by default. It keeps that service running with a silent notification while nothing plays, which turns into the media notification when another device does. The service type is then `specialUse`, because Android restricts `mediaPlayback` after a restart. `OtherDeviceStartReceiver` starts the service after a restart of the phone or an update of the app, and is only enabled together with the setting. The service checks the connection when the screen turns on, because it can die unnoticed while the phone sleeps. If Spotify plays on the same phone, Metrolist shows no second notification. Android requires the silent notification, but the service goes on when the user turns its channel off, and a tap on it opens that setting.

While the watch is in reach, `AndroidSpotifyConnect` runs a second `SpotifyConnect` for it. Spotify then lists the watch as a device of its own, and the phone passes the commands on. Both share the sign-in. The watch's device ID is derived from the phone's, so the phone can leave it out of the devices that it reads back from Spotify.

`CastDevice.kind` selects the icon in the device menu, and the badge on it shows whether Spotify, Metrolist or a cast receiver plays there.
