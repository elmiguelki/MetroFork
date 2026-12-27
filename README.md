# Metrolist fork by miguelki

This is a fork of [Metrolist](https://github.com/MetrolistGroup/Metrolist), a Material Design YouTube Music client, with several additional features. It is not an official Metrolist release.

[Download the latest release](https://github.com/elmiguelki/MetroFork/releases/latest)

## Added features

### Wear OS app

Browse your playlists, keep them offline, play music on the watch and control the phone's player. Changes sync with the phone.

The player on the watch shows what plays elsewhere, or what the watch plays by itself. Tap the device name to move the music between the watch, the phone, your Spotify devices and cast receivers. The phone's device menu also lists the watch.

<p>
  <img src="docs/images/watch-player.png" alt="Player on the watch" height="220">
  <img src="docs/images/watch-home.png" alt="Home screen on the watch" height="220">
</p>

The watch app needs Wear OS 3 or later. **This fork's phone app must also be installed on the phone connected to the watch.** The official Metrolist app cannot link with it, but both can stay installed on the phone.

### Smart shuffle

Mixes suggestions into your playlist that fit its songs, on the phone and the watch. Regular shuffle also repeats recently played songs less often and keeps songs of the same artist apart.

<p>
  <img src="docs/images/phone-smart-shuffle.png" alt="Smart shuffle suggestions in the queue on the phone" height="480">
  <img src="docs/images/watch-smart-shuffle.png" alt="Smart shuffle on the watch" height="220">
</p>

### Automix improvements

- More transitions match the beat of both songs.
- Automatic blends treat bass, vocals and the rest of the music separately.
- Mix also works with shuffle and smart shuffle.
- Smart reorder sorts a playlist by tempo and key.

### Auto DJ

An endless session picked from what you listen to. Ask for an artist, song, genre or mood by text or voice, change the mood at any time, and let the DJ introduce the music aloud. You can also control it from the watch while the music plays on the phone.

<p>
  <img src="docs/images/phone-dj.png" alt="Auto DJ on the phone" height="480">
  <img src="docs/images/watch-dj.png" alt="Auto DJ on the watch" height="220">
</p>

An AI service can optionally pick songs for your requests and write what the DJ says. It then receives your requests and the titles and artists of the songs.

### Spotify devices

Metrolist can join the devices of your Spotify account:

- **In Spotify:** the phone appears as *Metrolist (phone name)* with the song it plays, and other Spotify apps can control it. The watch appears as a device of its own while it plays by itself.
- **In Metrolist:** the player shows what Spotify plays on another device, such as a computer. You can control it, or move the music to the phone or the watch and back.

<p>
  <img src="docs/images/phone-spotify.png" alt="The phone shows and controls what Spotify plays on a computer" height="480">
  <img src="docs/images/watch-spotify.png" alt="The watch controls the same playback" height="220">
  <img src="docs/images/watch-devices.png" alt="Choosing the device that plays, on the watch" height="220">
</p>

To turn it on, open **Settings > Integrations > Spotify** on the phone, turn on **Show in Spotify** and sign in. The watch uses the phone's connection.

Good to know:

- Metrolist plays the music from YouTube Music, not from Spotify. A song can only move between them if both services have it.
- Nothing is added to your Spotify listening history.
- The connection starts when you open Metrolist. If Spotify starts playing while Metrolist is closed, no notification appears until you open it.

> [!CAUTION]
> This is off by default. Spotify has no official way to do this and its terms do not allow it, so it could suspend your account. Consider using a secondary account. It may also stop working at any time.

## Installation

Download both APKs from the [latest release](https://github.com/elmiguelki/MetroFork/releases/latest).

1. Install `metrolist-fork-<version>-phone.apk` on your Android phone.
2. Install the watch app from **Settings > Integrations > Watch app** on the phone, which finds watches with wireless debugging in your Wi-Fi network. You can also install `metrolist-fork-<version>-wearOs.apk` with `adb install`.
3. Open Metrolist on the phone, then on the watch. Your playlists sync automatically.

Metrolist tells you when a new version is out, and offers to update the watch when its version is older than the phone's. Versions up to 14.2.1-4 do not find the newer files, so update those once by hand.

Without a watch, you only need the phone APK. New texts appear in English until they are translated.

To build the apps yourself, see the [developer docs](docs/README.md) and the [Wear OS notes](docs/wear-os.md).

## Contributing

Anyone is free to open a pull request to add new features.

If you contribute to Metrolist and want to bring any of these features to the original project, feel free to contact me, [@elmiguelki](https://github.com/elmiguelki), to create a pull request in the [original repository](https://github.com/MetrolistGroup/Metrolist).

## Credits and license

[@elmiguelki](https://github.com/elmiguelki) is the main developer of this fork. The original Metrolist is developed by the [Metrolist team](https://github.com/MetrolistGroup) and its [contributors](https://github.com/MetrolistGroup/Metrolist/graphs/contributors). To support their work, see the [original project](https://github.com/MetrolistGroup/Metrolist#support-the-project). This fork uses the same [GPL-3.0 license](LICENSE).

> [!WARNING]
> Using Metrolist to access YouTube Music may violate YouTube's Terms of Service. You use it at your own risk. This project is not affiliated with, funded, authorized or endorsed by YouTube, Google LLC, MetroList MLS, or their affiliates and subsidiaries. All trademarks belong to their respective owners.
