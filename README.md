# FreeTurnLite for Windows

Small Windows desktop MVP for running the FreeTurn client core.

Requires FreeTurn core v5.1.0 (`hackdiaz-dev/free-turn-proxy`), built with the
patch from `core-patches` for the WorkSpace captcha (see
[Core Binary](#core-binary)). Cores before
v5.0.0 do not know `-vk-cookies-file`, and their anonymous VK sign-in no longer
works: VK answers `anonymous calls are disabled`. The `workspace` provider needs
v5.1.0. The server must
run core v4.0.0 or newer: older servers do not acknowledge the Client ID and the
client stops with `server did not acknowledge client ID`.

Features:

- imports `freeturn://` share links, including the call link, obfuscation timing
  and KCP profile they carry;
- connects through VK Calls TURN relays, VK WorkSpace guest relays
  (`-provider workspace`) or directly (`-provider direct`);
- uses subscriptions (`-sub`) instead of a fixed server;
- starts and stops `free-turn-proxy.exe`, letting it release routes and TURN
  allocations on stop;
- exports WireGuard config for external WireGuard/Amnezia clients;
- rewrites the first `[Peer] Endpoint` to the local FreeTurn listener;
- stores settings in `%APPDATA%\FreeTurnLite\config.properties`;
- signs in to VK in a separate browser window and keeps the VK session for the
  core (`-vk-cookies-file`);
- shows core stdout/stderr logs;
- checks GitHub for a newer FreeTurnLite release.

## Updates

At startup FreeTurnLite asks the GitHub API for the latest release of
`vanbujhm/freeturn-lite-windows` (drafts and pre-releases are skipped). When it
is newer than the running version, the log says so and the `Check for updates`
button turns into `Update to <version>`, which opens the release page. The app
does not download or install anything by itself.

`Check at startup` turns the automatic check off; the setting is saved at once.
`Check for updates` always checks on demand and reports the result. The request
carries only the `FreeTurnLite/<version>` User-Agent.

## Build Without Gradle

```powershell
powershell -ExecutionPolicy Bypass -File .\freeturn-lite-windows\build.ps1
```

The double-clickable launcher is generated at:

```text
freeturn-lite-windows\build\jpackage\FreeTurnLite\FreeTurnLite.exe
```

Move/copy the whole `FreeTurnLite` folder, not only the `.exe`.

## Tests

```powershell
powershell -ExecutionPolicy Bypass -File .\freeturn-lite-windows\test.ps1
```

When `core\free-turn-proxy.exe` exists, the tests also run the real core to check
its flags and clean shutdown.

## Core Binary

The app needs the Windows FreeTurn client binary here before building:

```text
freeturn-lite-windows\core\free-turn-proxy.exe
```

Build it from the pinned core release with the patches from `core-patches`
(needs git and Go; when the installed Go is older than the core's `go.mod`,
1.27.4 for v5.1.0, the script asks Go for that toolchain):

```powershell
powershell -ExecutionPolicy Bypass -File .\freeturn-lite-windows\build-core.ps1
```

The script clones the core into `core\src`, applies the patches and builds with
the same flags as the core's release build. The version reads
`5.1.0+workspace-captcha`. `0001-cli-workspace-captcha.patch` connects the core's
WorkSpace captcha solver to the command-line client, which the release core
only does in the Android app (see [VK WorkSpace](#vk-workspace)).

`download-core.ps1` downloads the official release binary, verified against
`checksums.txt`. It works too, except that a WorkSpace captcha stops it.

The app also searches for the core in:

- `FreeTurnLite\core\free-turn-proxy.exe`
- `FreeTurnLite\free-turn-proxy.exe`
- `FreeTurnLite\app\free-turn-proxy.exe`

## VK Session

Since December 2026 VK refuses anonymous calls, so core v5 takes TURN relays
on behalf of a signed-in VK account. Captcha is gone with it, and so are the
`Manual captcha` and `Advanced captcha` options.

`Log in to VK…` opens Chrome (or Edge when Chrome is not installed) in a new
window with its own temporary profile, not your usual one, at
`https://id.vk.ru/account/`. Sign in there as usual. Once the `remixsid` cookie
appears, FreeTurnLite reads the VK cookies of that profile through the
browser's DevTools port (bound to `127.0.0.1` for the length of the sign-in),
closes the window and deletes the temporary profile. Closing the window or
`Cancel login` stops the sign-in.

The session is saved to `%APPDATA%\FreeTurnLite\vk_session.json` and passed to
the core with `-vk-cookies-file`; the core updates that file when VK rotates
the cookies. It is the key to your VK account: do not share it. `Forget`
deletes it. Without Chrome or Edge, sign in to `vk.ru` in any browser, copy
the `Cookie` request header from its developer tools and use
`Paste cookies…`.

When VK rejects the session, the core stops with `VK_SESSION_EXPIRED`: sign in
again and restart the core.

## Several Calls

The core takes TURN relays from every link in `Call links` at once and opens
`-n` streams per link, so more calls give more streams and more speed. Put
several links, one per line, into `Call links`: VK Calls links or VK WorkSpace
guest links, but not both kinds together, because the core rejects mixed links.

`New VK calls` (1 to 12) makes FreeTurnLite create that many new VK calls on
behalf of the signed-in VK account at every start, the way the Android app 6.2.0
does: `login.vk.ru/?act=web_token` with the session cookies, then
`calls.start` for each call. The new links go to the core only: they are not
saved and are hidden in the log, and `Call links` is not used while the
setting is on. `0` turns it off. VK may treat creating several calls as
suspicious activity and restrict the account, so FreeTurnLite asks once
before turning it on. When VK refuses a call, the core is not started and the
log says how many calls were created and why.

## VK WorkSpace

Core v5.1.0 can also take TURN relays as a guest of a VK WorkSpace call. Put
guest links like `https://calls.myteam.mail.ru/join/<code>` into
`Call links`. Such links switch the `vk` provider to `workspace` on their own,
or pick `workspace` explicitly. No VK account or VK session is needed, so the
VK session row, `Platform` and `streams-per-cred` are off for these links.
VK Calls and WorkSpace links cannot be mixed in one configuration.

When the WorkSpace service asks for a captcha, the patched core opens the captcha
page in the default browser through its local proxy (`127.0.0.1`), waits up to
30 seconds for the page to finish its proof-of-work, then confirms the captcha
itself and retries the join. Usually there is nothing to click; the browser tab
can be closed afterwards. One captcha page is shown at a time. The official
release core has no such handler in its command-line client and stops with
`automatic CAPTCHA handler is unavailable`.

## WireGuard / Amnezia

Paste a server WireGuard `.conf` into `WireGuard .conf`, then use `Copy WG config`
or `Save WG config`. FreeTurnLite rewrites `Endpoint` to the local listener,
for example:

```text
Endpoint = 127.0.0.1:9000
```

When using an external VPN client, exclude `free-turn-proxy.exe` from the VPN
tunnel if split tunneling is available. Otherwise the FreeTurn transport may be
routed through the VPN it is carrying, causing a loop and no internet.

Without split tunneling, enable `Exclude TURN from VPN (-routes)` and run
FreeTurnLite as administrator. The core then adds routes to the TURN servers it
uses and removes them on stop. Start the VPN only after the log shows
`Ensuring route to ...`. The official WireGuard app blocks untunneled traffic
when `AllowedIPs` is `0.0.0.0/0`, which also blocks these routes: use
`AllowedIPs = 0.0.0.0/1, 128.0.0.0/1` there.
