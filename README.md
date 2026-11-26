# Router Signal

An Android companion app for the **ZLT T10D MAX** 4G router. Shows signal
strength, connection state and the current network mode, switches network
modes, and reads and sends the router SIM's text messages and USSD codes.
Includes a Quick Settings tile for signal at a glance.

> **Disclaimer:** This is an independent, reverse-engineered client. It is **not
> affiliated with, endorsed by, or supported by ZTE, MTN, or any carrier**. The
> API it talks to is undocumented and can break on a firmware update with no
> notice.

It is a port of the protocol handling and the web dashboard from the
[`zltrouter`](https://github.com/exbyte-dev/zltrouter) Python project, which is
where the protocol was reverse-engineered and live-verified. That project's
`docs/protocol.md` is the reference for anything below.

## What it does

Four tabs, matching the web dashboard's, with the signal reading pinned above
the other three so it stays on screen whichever one is open:

- **Signal** — strength as bars and a plain word, the dBm figure beside it; the
  internet connection and network type; the network mode switch (Automatic, 4G,
  4G/3G, 3G, 2G); a fifteen-minute walk-test graph for finding the best spot for
  the router; and every reading (RSRP, RSSI, SNR, RSRQ, band, cell, the router's
  own bars)
- **Messages** — the router SIM's inbox with an unread count on the tab. Tap to
  read, reply, mark read or delete; long-press to select several. Compose shows
  how many SMS parts a message costs, and when one character forces Unicode
- **USSD** — dial codes and answer interactive menus as a conversation; save the
  codes you use often as one-tap chips
- **Speed** — download, upload and ping, measured from the phone (see below)

Plus a light/dark/system theme choice, a choice of refresh rate, a Quick
Settings tile, and a demo mode so the whole app can be seen working without a
router at all.

## Network behaviour

The app talks to your router and, only when you press **Run test** on the Speed
tab, to a public speed-test server (`speed.cloudflare.com`, over HTTPS). That
test is the one exception, it never runs on its own, and it sends nothing about
you — it downloads and uploads blank bytes and times them. It measures the
phone's connection, so it measures the router only while the phone is on the
router's Wi-Fi. A run moves up to about 35 MB.

There is no analytics, no crash reporting and no telemetry, and the dependency
list is AndroidX, Kotlin, OkHttp and kotlinx-serialization — nothing that
reports usage anywhere. `INTERNET` is the only permission it declares. Messages
are read from the router's SIM through the router; the app never asks for, or
has, access to the phone's own SMS.

Demo mode makes no network connections at all, the speed test included (its
figures are simulated). `DemoTransport` is an OkHttp interceptor that answers
the `reqproc` calls in-process — signal, mode, SMS and USSD — plugged into the
`baseClient` parameter `ZltClient` already takes — so the login handshake, the
parsing, the repository and the whole UI run exactly as they do against real
hardware, which is the point. It exists so the app can be evaluated, and
reviewed for the Play Store, without a ZLT T10D MAX on the desk.

The router speaks plain HTTP on the LAN, so cleartext has to be allowed. It is
allowed narrowly, in two layers:

- `network_security_config.xml` denies cleartext by default and re-permits it
  only for an enumerated list of private gateway addresses. Android's network
  security config matches hostnames and has no notion of a CIDR range, so
  "RFC1918 only" cannot be written directly — the addresses have to be listed.
  The list is produced by `tools/gen_network_security_config.py`, so what it
  covers is reviewable and reproducible rather than hand-maintained.
- `HostValidation` rejects anything outside RFC1918 and the CGNAT range at the
  point you type it, so the app cannot be aimed at a public address by hand.

If your router sits on an unusual address that the generated list misses, the
app will say so specifically rather than failing generically. Add the address
to `tools/gen_network_security_config.py`, re-run it, and rebuild.

Your router password is sealed with an AES-GCM key generated in the Android
Keystore, so what sits in DataStore is ciphertext that means nothing off the
device. Backups are excluded for the same reason.

## Building

Needs JDK 17+ and an Android SDK with platform 36.

```sh
./gradlew assembleDebug        # debug APK
./gradlew testDebugUnitTest    # unit tests
./gradlew assembleRelease      # release APK
./gradlew bundleRelease        # release AAB, which is what Play takes
```

`local.properties` needs `sdk.dir` pointing at your SDK, as usual. The SDK needs
`platforms;android-36` and `build-tools;36.0.0`; the emulator and a system image
are only needed for capturing store screenshots.

### Release signing

Release builds are signed from a gitignored `keystore.properties`. Without it
the release build still succeeds, unsigned, so a fresh clone builds for anyone.

```sh
keytool -genkeypair -v \
  -keystore ~/zlt-companion-release.jks \
  -alias zlt-companion \
  -keyalg RSA -keysize 4096 -validity 10000

cp keystore.properties.example keystore.properties
# then fill in the paths and passwords
```

**Back the keystore up somewhere off this machine.** Losing it means never being
able to ship an update that existing installs will accept.

### Verifying a downloaded APK

Releases are signed with the key below. Android refuses to install an update
signed by a different key, so this fingerprint is also what proves a download
came from here:

```
SHA-256  9a:ff:2a:6f:b0:f9:6a:a1:7b:30:a3:1e:a6:21:80:a9:fd:6b:32:e7:60:ec:c0:ef:44:55:17:57:0e:8b:cd:a8
```

Check a download against it before installing:

```sh
apksigner verify --print-certs app-release.apk
```

### If this ever goes to Google Play

Play App Signing normally has Google generate its own app signing key. Do **not**
accept that here. Anyone who sideloaded a release from GitHub would then be
unable to update to the Play build — the signatures would not match, and Android
would make them uninstall first and lose their settings.

Enrol by uploading `zlt-companion-release.jks` as the app signing key instead, so
both channels ship the same signature. That choice is made once, at enrolment,
and cannot be changed afterwards.

## How it is put together

```
net/    The protocol port. ZltAuth (login encoding), ZltClient (proc_get,
        proc_post, session, lockout guard), ZltMessaging (SMS and USSD),
        ZltCodec (UCS2, GSM7, sms_time, msg_id), ZltProtocol (every
        device-specific constant), HostValidation, DemoTransport (the canned
        router).
data/   SettingsStore and the Keystore cipher, RouterRepository, AppGraph (the
        one shared repository), the signal quality thresholds, SignalHistory
        (the walk test), UssdCodeStore, SpeedTest, StatusCache for the tile.
ui/     Compose: the app shell, one file per tab, Settings, the ViewModels.
        Each tab is a stateless *Content composable plus a ViewModel that
        implements its actions interface.
tile/   The Quick Settings tile.
```

Anything device-specific lives in `net/ZltProtocol.kt`, mirroring how the Python
keeps its constants in one block: different firmware should need changes there
and nowhere else.

### Notes worth knowing before changing the protocol code

- **The password encoding is not what it looks like.** It is
  `Base64(ascii(lowercase_sha256_hex(nonce + password)))` — the digest becomes a
  64-character hex *string* first, and that string is what gets Base64-encoded.
  Encoding the raw digest bytes gives a plausible 44-character value that the
  router rejects. `ZltAuthTest` pins this against vectors generated from the
  Python.
- **The router locks out after five wrong passwords.** The client reads
  `psw_fail_num_str` (which counts attempts *remaining*, not failures) before
  every login and refuses to try below two. Do not remove this guard, and do not
  debug encoding problems against live hardware.
- **A rejected password is never retried by itself.** The app polls, so a
  client that kept retrying would spend all five attempts within a minute. Once
  the router says no, that client stops trying; saving settings or tapping Try
  again builds a fresh one for a single attempt.
- **The last attempt is the user's to spend.** Polls keep the below-two guard,
  but a sign-in the user asked for may use the final attempt, after the screen
  warns that a wrong password locks the router for five minutes. Without this, a
  router left on its last attempt could never be signed in to from the app.
- **`net_select` is the key that holds the configured mode** on this firmware,
  not `net_select_mode` or `m_netselect_save`, both of which come back empty.
  The fallback order exists for other builds.
- **3G is `TD_W`, not `Only_WCDMA`.**
- **LOGIN answers `"0"` or `"4"`; every other write answers `"success"`.**
- **The status keys and the mode keys go out as one `proc_get`.** They are all
  plain scalar keys and `multi_data` joins as many as are asked for, so there is
  no reason to make two round trips — and making two meant the mode went stale.
  If firmware ever refuses a list that long, `snapshot()` notices the mode keys
  missing from the response and re-reads them separately.
- **With `network_type: No Service` the device still echoes a stale `rssi` and
  `signalbar`.** Those are ignored for the headline reading and the walk-test
  graph, and shown only under Readings.
- **Every tab shares one client, and so one session** (`AppGraph`). The device
  keeps one session per login, so a second client logging in for the inbox
  would end the one the signal poll is using.
- **The unread count is counted from the inbox rows**, never read from
  `sms_unread_num`, which was seen reporting 0 with unread rows present.
- **SMS and USSD polls are bounded by attempt count**, not a wall clock, so
  they run deterministically under the test dispatcher.

## Testing

124 unit tests, all on the JVM — no device or emulator needed.

```sh
./gradlew testDebugUnitTest
```

`RouterMock` mirrors `tests/router_mock.py` from the Python project, and as
there it spells out the cmd names rather than importing the constants, so a
rename breaks a test rather than moving both sides at once. The SMS and USSD
vectors (UCS2 bodies, `sms_time`, the `msg_id` format, the DCS rules) are the
ones the Python suite pins, so the two ports are held to the same bytes.

## Known limits

- **The Quick Settings tile is not live.** Android only calls a tile's
  `onStartListening` while the shade is open, so keeping one updating on a timer
  would need a foreground service. The tile paints its last cached reading
  immediately and refreshes in the background, so it is current within about a
  second of opening the shade.
- **`ppp_status` is interpreted for three captured values.** `ppp_connected`,
  `ppp_connecting` and `ppp_disconnected` are named;
  anything else is shown verbatim, because there is no capture of the other
  states to work from.
- **IPv4 addresses only**, no hostnames and no port. The router is reached by
  address on the LAN.
