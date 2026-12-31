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
- **Lets some applications and sites go directly.**
- **Fits into the system:** a button for the quick settings and "Always-on VPN".

**It sends nothing to us.** To see whether a server works it asks `cp.cloudflare.com` or `www.gstatic.com` through it for an
empty page, the same one that phones and browsers ask for.

## Build

The app needs Android 8 or later. To build it you need Go 1.27, JDK 17 or later and the Android SDK 37 with an NDK. The library
has to lie next to this folder, in `../placebo`.

```bash
cd android
./build-core.sh && ./licenses.sh
./gradlew assembleRelease
```

There is one APK for each kind of processor in `app/build/outputs/apk/release`, without a signature. For a try on your own
phone `./gradlew installDebug` is enough.

## Tests

```bash
cd core && go test .
```

It plays a phone with a network stack of its own and connects it to servers of all protocols in the same program. To check
servers of yours, put their links or a file of AmneziaWG into a file:

```bash
PLACEBO_SERVERS=servers.txt go test -run TestRealServers -v .
```

The race detector works too, without VLESS and AmneziaWG.

```bash
cd android && ./gradlew testDebugUnitTest
```

This draws every page without a phone, in both themes and with large letters. Look at the pictures in `app/build/screens`.

## Where things are

| | |
|---|---|
| `core` | everything about the network, in Go, the same for every platform |
| `core/engine.go` | which server to use and when to leave it |
| `core/tunnel.go` | the traffic of the phone: TCP, UDP and what goes directly |
| `core/placebo.go`, `vless.go`, `amneziawg.go` | reading links and files, connecting |
| `core/list.go` | asking a server for everything the access includes, [the format](https://github.com/only-ports/hopium/blob/main/docs/list.md) |
| `core/android` | the bridge to the app |
| `android/app` | the app: the VPN service, the pages, the texts |

A new language is a folder `res/values-..` with its own `strings.xml`.

## License

GPL-3.0 with [a permission for app stores](LICENSE-STORES.md). The names and logos are not a part of it: take the code, but
give your version another name.
