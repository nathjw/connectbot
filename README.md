[![Build Status](https://github.com/nathjw/connectbot/actions/workflows/pr-checks.yml/badge.svg?event=pull_request)](https://github.com/nathjw/connectbot/actions/workflows/pr-checks.yml)

# ConnectBot

ConnectBot is a [Secure Shell](https://en.wikipedia.org/wiki/Secure_Shell)
client for Android that lets you connect to remote servers over a
cryptographically secure link.

On hosts with visible [NVIDIA Sync Custom Apps](docs/nvidia-sync.md), this fork
opens the app list after SSH login. Tap **Terminal** to use the shell, or turn
off **Open apps first on this host** to skip discovery on future connections.

### Post-quantum support

ConnectBot supports hybrid ML-KEM-768/X25519 or SNTRUP761/X25519 key exchange.
ML-DSA-44/Ed25519 and ML-DSA-87/P-384 are available for host and client
authentication with a compatible provider and server. These exportable software
keys support optional passphrase encryption. Open **Connection info** to check
the negotiated key exchange and server host key separately. [Learn about
post-quantum SSH](https://connectbot.org/guides/post-quantum-ssh/).

## How to install

Download the signed OSS APK from [this fork’s GitHub releases](https://github.com/nathjw/connectbot/releases).
Open the APK on Android to install or update it. The package is
`org.nathjw.connectbot`, so it can coexist with upstream ConnectBot. It has its own
settings and signing key. Each release also includes a SHA-256 checksum.
The expected signing certificate SHA-256 fingerprint is

`b8019f8f76dba4ef383b9d432278d25af0dfec2f5bcb8922cfb98260a0066109`

For upstream ConnectBot, see [Google Play](https://play.google.com/store/apps/details?id=org.connectbot)
and the [upstream verification guide](https://connectbot.org/guides/verify-installation/).

## Architecture

### Major dependencies

The ConnectBot app uses these libraries to provide its functionality:
* [ConnectBot Terminal](https://github.com/connectbot/termlib) &mdash; the
  terminal emulator used by the app is also created and maintained by the
  ConnectBot author, Kenny Root.
* [ConnectBot SSH (cbssh)](https://github.com/connectbot/cbssh) &mdash; a
  Kotlin SSH client library for authentication, interactive shells, SFTP,
  and port forwarding.
* [ConnectBot Telnet (cbtelnet)](https://github.com/connectbot/cbtelnet)
  &mdash; a Kotlin Telnet client library with coroutine-based sessions.

## Compiling

### Android Studio

ConnectBot is most easily developed in [Android Studio](
https://developer.android.com/studio/). You can import this project
directly from its project creation screen by importing from the GitHub URL.

### Command line

To compile ConnectBot using `gradlew`, you must first specify where your
Android SDK is via the `ANDROID_HOME` environment variable. Then
you can invoke the Gradle wrapper to build:

```sh
./gradlew build
```

### Continuous integration

[PR checks](.github/workflows/pr-checks.yml) runs the required Android build on each pull request.
To run the same checks locally with JDK 17 and the Android SDK, use

```sh
./gradlew -p build-logic check
./gradlew spotlessCheck :ctap2:check :ctap2-android:lintDebug :ctap2-android:testDebugUnitTest \
  :app:lintOssDebug :app:testOssDebugUnitTest :app:assembleOssDebug
```

### Publishing an APK

Run [Release Android APK](.github/workflows/releases.yml) on `main` with a new
tag such as `v1.2.3` or `v1.2.4-rc.1`. Pushing a matching tag for a commit
on `main` also starts the workflow. Use increasing versions for Android updates.
Major versions run from 0 to 209, minor and patch from 0 to 99, and RC numbers
from 1 to 998. A stable release sorts after all RCs of its version.

The build tests the selected commit and creates one unsigned OSS APK. A separate
job signs it and checks its certificate, application ID and version before
publishing the APK and checksum from a draft. RCs are marked as prereleases.
The last job downloads the assets and verifies the checksum and immutable release.

Keep `main` and `v*` protected. Restrict the GitHub `release` environment to
that branch and those tags, and enable immutable releases. Configure two
environment secrets, `ANDROID_KEYSTORE_BASE64` (base64-encoded PKCS12 keystore,
alias `connectbot`) and `ANDROID_KEYSTORE_PASSWORD` (same key and store password).
Back up the key and password privately. Losing them prevents in-place updates.
PR builds have read-only permissions and no release credentials.
