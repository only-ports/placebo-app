<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/logo-dark.svg">
    <img src="docs/images/logo-light.svg" alt="Placebo" height="60">
  </picture>
</p>

<p align="center">
  Android app for Placebo, VLESS and AmneziaWG<br>
  that goes on to the next server when one is blocked.
</p>

<p align="center">
  <a href="#what-it-does">What it does</a> &middot;
  <a href="#build">Build</a> &middot;
  <a href="https://github.com/only-ports/placebo">The protocol</a> &middot;
  <a href="https://github.com/only-ports/hopium">Your own servers</a>
</p>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/screens-dark.png">
  <img src="docs/images/screens-light.png" alt="Three screens: connected through Warsaw with the traffic by HTTP/3 and HTTP/2, a spare in use because the chosen server does not answer, and the settings">
</picture>

<br>

> [!NOTE]
> This is an early version. There is no APK to download yet, [build it](#build) yourself.

## Protocols

| | |
|---|---|
| **[Placebo](https://github.com/only-ports/placebo)** | looks like a browser on an ordinary site and opens new sites fast |
| **VLESS** | with REALITY, XHTTP and the other usual transports, by Xray inside of the app |
| **AmneziaWG** and WireGuard | over UDP |

A server comes as a link, a QR code or a file. [Hopium](https://github.com/only-ports/hopium) makes all of them. With a server of
Hopium one link is enough: the app gets all other entries of the access through it and learns by itself when a port changes or a
server is added. After new keys you still need the new link.

## What it does

- **Goes on when a server is blocked.** It tries the chosen one first and the others of the same route after it. While
  nothing works, nothing goes past the servers.
- **Notices silence.** It checks a server when applications speak and nobody answers, because a blocked one often stays silent
  instead of closing.
- **Shows how the traffic goes:** by HTTP/3 or HTTP/2, how fast and why.
- **Lets some applications and sites go directly,** or only the chosen ones through a server. An application that is kept out can
  not get into the tunnel by itself either (Android 10 and later).
- **Moves its settings in one file,** with a password if you want one. It also takes servers and lists of applications and sites from
  v2rayNG, Hiddify, WireGuard and mihomo, and the lists from Amnezia.
- **Fits into the system:** a button for the quick settings and "Always-on VPN".

**It sends nothing to us.** To see whether a server works it asks `cp.cloudflare.com` or `www.gstatic.com` through it for an
empty page, the same one that phones and browsers ask for.

## Build

You need Go 1.27 and JDK 17 or later. The library has to lie next to this folder, in `../placebo`.

**Android** 8 or later. It also needs the Android SDK 37 with an NDK.

```bash
./android/build-core.sh && ./licenses.sh android
./gradlew :android:assembleRelease
```

There is one APK for each kind of processor in `android/app/build/outputs/apk/release`, without a signature. For a try on your
own phone `./gradlew :android:installDebug` is enough.

**Windows, macOS and Linux.** This is work in progress.

```bash
./desktop/build-service.sh && ./licenses.sh desktop
./gradlew :desktop:run
```

The window is an ordinary program. What holds the connection is a service: it changes the network of the whole computer, so it
needs the rights of an administrator once, when it is installed. The window asks for that with the first connection.

## Tests

```bash
cd core && go test ./...
```

It plays a phone with a network stack of its own and connects it to servers of all protocols in the same program. To check
servers of yours, put their links or a file of AmneziaWG into a file:

```bash
PLACEBO_SERVERS=servers.txt go test -run TestRealServers -v .
```

The race detector works too, without VLESS and AmneziaWG.

```bash
./gradlew :shared:desktopTest :android:testDebugUnitTest :desktop:test
```

This draws every page without a phone and without a window, in both themes and with large letters. Look at the pictures in
`android/app/build/screens` and `desktop/build/screens`.

The tunnel of a computer changes its whole network. On Linux `core/service/try.sh` tries it in containers. For Windows and macOS
GitHub does that after every push, on machines that are thrown away afterwards.

## Where things are

| | |
|---|---|
| `core` | everything about the network, in Go, the same for every platform |
| `core/engine.go` | which server to use and when to leave it |
| `core/tunnel.go` | the traffic of the device: TCP, UDP and what goes directly |
| `core/placebo.go`, `vless.go`, `amneziawg.go` | reading links and files, connecting |
| `core/list.go` | asking a server for everything the access includes, [the format](https://github.com/only-ports/hopium/blob/main/docs/list.md) |
| `core/android` | the bridge to the app on Android |
| `core/service` | the service for computers |
| `shared` | servers, settings and lists, in Kotlin for every platform |
| `ui` | the pages in Compose, for Android and computers |
| `android/app`, `desktop` | what only one of them has |

A new language is a folder `ui/src/commonMain/composeResources/values-..` with its own `strings.xml`.

## License

GPL-3.0 with [a permission for app stores](LICENSE-STORES.md). The names and logos are not a part of it: take the code, but
give your version another name.
