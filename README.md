# Cassette

**Cassette** es mi versión personal de [VLC for Android](https://code.videolan.org/videolan/vlc-android) 3.7.2, pensada sobre todo para oír mi música en el coche con Android Auto. La he hecho junto a [Claude](https://claude.com/claude-code) (Anthropic), que escribió casi todo el código mientras yo probaba en mi móvil y en el coche. **No es un producto de VideoLAN** ni pretende sustituir a VLC: es un experimento que comparto por si a alguien le sirve.

*English below.*

## Qué cambia respecto a VLC

- **Letras sincronizadas.** Busca primero un `.lrc` junto a la canción, después en su caché y, si no, en [LRCLIB](https://lrclib.net) (solo acepta letras cuya duración coincida ±3 s). Pantalla de letra en el reproductor (verso resaltado, toca un verso para saltar a él, ajuste de ±0,5 s por canción) y **el verso actual en Android Auto**, partido en trozos para que quepa en la tarjeta junto al mapa.
- **Aleatorio de verdad.** VLC saltaba a una pista al azar, pero la cola seguía en su orden. Ahora la cola se baraja y, al quitar el aleatorio, vuelve a su orden original.
- **Discos en su orden.** En Android Auto las pistas salen por número de disco y pista, no por orden alfabético, y los discos de un artista salen por año.
- **Editor de etiquetas** (canción o disco entero) con búsqueda en [MusicBrainz](https://musicbrainz.org) que empareja cada fichero con su pista.
- **Revisar biblioteca** (Ajustes › Audio). Lee las etiquetas reales de los ficheros y propone arreglos para lo que hace que VLC mezcle discos o los desordene:
  - falta el «artista del álbum»: dos «Greatest Hits» de grupos distintos acaban siendo un solo disco con una sola portada;
  - falta el número de disco en subcarpetas CD1/CD2;
  - canciones sin título o sin número de pista;
  - canciones que la biblioteca no tiene.

  Guarda una copia de las etiquetas antiguas para poder deshacerlo.
- Nombre, icono y id propios (`app.cassette.player`), así que se instala al lado de VLC; sin las actualizaciones nightly de VLC.

## Limitaciones

- Es una versión de uso personal: los textos nuevos están casi todos en español y escritos directamente en el código.
- `libvlc` y `medialibrary` se usan precompilados desde Maven (los módulos nativos se quitaron de `settings.gradle`), así que no cambia nada del código C/C++.
- Los ficheros `.opus` no se pueden editar (la librería de etiquetas, [jaudiotagger](https://bitbucket.org/ijabz/jaudiotagger), no los lee).
- No hay APK publicado: si lo quieres, compílalo.

## Compilar

Necesitas JDK 17 y el SDK de Android.

```bash
./gradlew :application:app:assembleDebug
```

El APK sale en `application/app/build/outputs/apk/debug/`.

Los cambios están en la rama `cassette`, sobre la etiqueta `3.7.2` de VLC. Casi todo el código nuevo está en `application/vlc-android/src/org/videolan/vlc/lyrics/` y `.../tags/`.

---

## English

**Cassette** is my personal fork of VLC for Android 3.7.2, built mostly for listening to my music in the car through Android Auto, written together with [Claude](https://claude.com/claude-code). It is **not affiliated with VideoLAN**. Changes:

- synced lyrics (`.lrc` sidecar → cache → LRCLIB), full-screen lyrics view and the current line on Android Auto;
- shuffle that really shuffles the queue and restores it;
- albums in track order and artists' albums by year in Android Auto;
- a tag editor with MusicBrainz lookup and a "review library" screen that finds the tagging problems that make VLC merge or misorder albums (missing album artist, missing disc numbers in CD1/CD2 folders, missing titles or track numbers, files the library missed), with undo.

Most new UI text is Spanish and hard-coded. Build with `./gradlew :application:app:assembleDebug` (JDK 17).

## Licencia / License

Igual que VLC for Android: GPLv2 o posterior (ver `COPYING`). jaudiotagger es LGPL. Gracias a VideoLAN y a todos los que han hecho VLC.

---

*Lo que sigue es el README original de VLC for Android.*

# VLC for Android

This is the official **Android** port of [VLC](https://videolan.org/vlc/).

VLC on Android plays all the same files as the classical version of VLC, and features a media database
for Audio and Video files and stream.

- [Project Structure](#project-structure)
- [LibVLC](#libvlc)
- [License](#license)
- [Build](#build)
  - [Build Application](#build-application)
  - [Build LibVLC](#build-libvlc)
- [Contribute](#contribute)
  - [Pull requests](#pull-requests)
  - [Translations](#translations)
- [Issues and feature requests](#issues-and-feature-requests)
- [Support](#support)

## Project Structure

Here are the current folders of vlc-android project:

- extension-api : Application extensions SDK (not released yet)
- application : Android application source code, organized by modules.
- buildsystem : Build scripts, CI and maven publication configuration
- libvlc : LibVLC gradle module, VLC source code will be cloned in `vlc/` at root level.
- medialibrary : Medialibrary gradle module

## LibVLC

LibVLC is the Android library embedding VLC engine, which provides a lot of multimedia features, like:

- Play every media file formats, every codec and every streaming protocols
- Hardware and efficient decoding on every platform, up to 8K
- Network browsing for distant filesystems (SMB, FTP, SFTP, NFS...) and servers (UPnP, DLNA)
- Playback of Audio CD, DVD and Bluray with menu navigation
- Support for HDR, including tonemapping for SDR streams
- Audio passthrough with SPDIF and HDMI, including for Audio HD codecs, like DD+, TrueHD or DTS-HD
- Support for video and audio filters
- Support for 360 video and 3D audio playback, including Ambisonics
- Ability to cast and stream to distant renderers, like Chromecast and UPnP renderers.

And more.

![LibVLC stack](https://images.videolan.org/images/libvlc_stack.png)

You can use our LibVLC module to power your own Android media player.
Download the `.aar` directly from [Maven](https://search.maven.org/artifact/org.videolan.android/libvlc-all) or build from source.

Have a look at our [sample codes](https://code.videolan.org/videolan/libvlc-android-samples).

## License

VLC for Android is licensed under [GPLv2 (or later)](COPYING). Android libraries make this, de facto, a GPLv3 application.

VLC engine *(LibVLC)* for Android is licensed under [LGPLv2](libvlc/COPYING.LIB).

## Build

Native libraries are published on bintray. So you can:

- Build the application and get libraries via gradle dependencies (JVM build only)
- Build the whole app (LibVLC + Medialibrary + Application)
- Build LibVLC only, and get an .aar package

### Build Application

VLC-Android build relies on gradle build modes :

- `Release` & `Debug` will get LibVLC and Medialibrary from Bintray, and build application source code only.
- `SignedRelease` also, but it will allow you to sign application apk with a local keystore.
- `Dev` will build build LibVLC, Medialibrary, and then build the application with these binaries. (via build scripts only)

### Build LibVLC

You will need a recent Linux distribution to build VLC.
It should work with Windows 10, and macOS, but there is no official support for this.

#### Setup

Check our [AndroidCompile wiki page](https://wiki.videolan.org/AndroidCompile/), especially for build dependencies.

Here are the essential points:

On Debian/Ubuntu, install the required dependencies:
```bash
sudo apt install automake ant autopoint cmake build-essential libtool-bin \
    patch pkg-config protobuf-compiler ragel subversion unzip git \
    openjdk-8-jre openjdk-8-jdk flex python wget
```

Setup the build environment:
Set `$ANDROID_SDK` to point to your Android SDK directory
`export ANDROID_SDK=/path/to/android-sdk`

Set `$ANDROID_NDK` to point to your Android NDK directory
`export ANDROID_NDK=/path/to/android-ndk`

Then, you are ready to build!

#### Build

`buildsystem/compile.sh -l -a <ABI>`

ABI can be `arm`, `arm64`, `x86`, `x86_64` or `all` for a multi-abis build

You can do a library release build with `-r` argument

#### Medialibrary

Build Medialibrary with `-ml` instead of `-l`

## Contribute

VLC is a libre and open source project, we welcome all contributions.

Just respect our [Code of Conduct](https://wiki.videolan.org/CoC/), and if you want do contribute to the UI or add a new feature, please open an issue first so there can be a discussion about it.


### Pull requests

Pull requests must be proposed on our [gitlab server](https://code.videolan.org/videolan/vlc-android/).

So you must create an account, fork vlc-android project, and propose your merge requests from it.

**Except for translations**, see the section below.

### Translations

You can help improving translations too by joining the [transifex vlc project](https://app.transifex.com/yaron/vlc-trans/dashboard/)

Translations merge requests are then generated from transifex work.

## Issues and feature requests

VLC for Android bugtracker is hosted on [VideoLAN gitlab](https://code.videolan.org/videolan/vlc-android/issues)  
Please look for existing issues and provide as much useful details as you can (e.g. vlc app version, device and Android version).

A template is provided, please use it!

Issues without relevant information will be ignored, we cannot help in this case.

## Support

- For usage support, use the in-app feedback option in the `About` screen
- Android mailing list: android@videolan.org
- bugtracker: https://code.videolan.org/videolan/vlc-android/issues
- IRC: *#videolan* channel on [libera](https://libera.chat/)
- VideoLAN forum: https://forum.videolan.org/viewforum.php?f=35
