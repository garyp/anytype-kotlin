# API bridge: maintainer notes

How the API bridge is built, tested and released. For connecting an app to Anytype, see
[integration.md](integration.md). For the contract tests against real heart, see
[scripts/api-bridge/README.md](../../scripts/api-bridge/README.md).

## Heart comes from a fork

Upstream heart's mobile library never calls `api.SetMiddlewareParams`, so its local JSON API
answers every authenticated request with an empty HTTP 500. The app therefore depends on
`io.anyproto:anytype-heart-android:<version>` (`middlewareVersion` in `gradle/libs.versions.toml`)
built from the fork [garyp/anytype-heart](https://github.com/garyp/anytype-heart), branch
`apibridge` (PR garyp/anytype-heart#2). The branch is an upstream tag plus three commits:

1. the one-line fix in `clientlibrary/service/lib.go`, the only change meant for upstream;
2. CI changes that publish the Android library to the fork's GitHub Packages, with a `platform`
   input for manual runs;
3. a patch to `modernc.org/libc` in the Android build, so heart runs on x86_64 emulators (below).

The PR targets `base-vX.Y.Z`, a fork branch at the upstream tag, so its diff shows only these
commits.

The upstream issue draft is [heart-issue-draft.md](heart-issue-draft.md) (not filed).

### Publishing heart

Run the fork's `Build` workflow manually on `apibridge` (Actions, Build, Run workflow) with
`platform = android` and `alpha_version = vX.Y.Z-apibridge.N`. It builds only the Android library,
on Linux, in about 10 minutes, and publishes it to `https://maven.pkg.github.com/garyp/anytype-heart`.
A version can be published only once. Don't push a `v*.*.*` tag to the fork: that builds every
platform on macOS for over two hours.

One-time setup of the fork:

- Enable Actions (GitHub disables workflows on new forks).
- Repository secrets: `UNSPLASH_KEY` (the Unsplash cover picker) and `INHOUSE_KEY` (in-house
  analytics). `ANYTYPE_PAT` is needed only if the build can't fetch a private dependency.

### Resolving it in the app

`settings.gradle` has a `HeartFork` repository restricted to `io.anyproto:anytype-heart-android`,
ahead of the anyproto one. It uses the `github.properties` credentials (`gpr.usr`, `gpr.key`); the
token needs `read:packages` and access to `garyp/anytype-heart`, since GitHub Packages requires a
token even for public packages. `mavenLocal()` comes first, so a local copy of the same version
wins: delete `~/.m2/repository/io/anyproto/anytype-heart-android/<version>` to force the download.

### Bumping heart

Heart follows the app: use the `middlewareVersion` of the upstream app release this branch is
rebased onto.

1. Fetch the new upstream tag into the fork clone (`git fetch https://github.com/anyproto/anytype-heart
   tag vX.Y.Z --no-tags`) and rebase `apibridge` onto it. Drop any commit upstream already has.
2. If heart's `modernc.org/libc` version changed, regenerate the patch in `scripts/android-libc/`
   and update `want` in `apply.sh`; the script refuses any other version.
3. Push the tag's commit to a fork branch `base-vX.Y.Z`, retarget the PR to it, and push `apibridge`.
4. Publish `vX.Y.Z-apibridge.N` as above, and tag that commit locally for the contract tests.
5. In this repository, set `middlewareVersion` and `HEART_TAG` in
   `scripts/api-bridge/run-contract-tests.sh`. Keep upstream's `.proto` files: they come from the
   same heart version.
6. Run the contract tests, and regenerate the client library's tool manifest (see integration.md).

### Dropping the fork

Once upstream calls `api.SetMiddlewareParams(mw)` in `clientlibrary/service`, depend on the
official artifact, remove the `HeartFork` repository from `settings.gradle`, and run the contract
tests against an upstream checkout.

## Consent and Connected apps

The consent sheet (`consent/`) asks for Access first ("Read and edit" by default, or "Only read"),
then Channels, with none pre-selected. Allow is disabled until a channel is chosen or "Allow access
to all channels" is on. It never pre-fills from an earlier approval. User-facing copy says
"channels"; heart and the API say "spaces".

Connected apps (`access/`) lists each app with access, channels and last used. It is also reachable
from Profile settings, Application, on Android 15+. An app's detail screen offers:

- Change access: `BridgeController.changeAccess` calls heart's `AccountLocalLink.UpdateApp`, so the
  key is kept and the new grant applies on the agent's next call. If `UpdateApp` fails or the
  account isn't running, the key is revoked and swept, so a narrowed grant never leaves a wide key
  alive. The approval already holds the new grant: the app's old key gets 401, and its next
  connect gets a fresh key with the new access, with no consent prompt.
- Disconnect, behind a confirmation. Opening Connected apps sweeps the queued revokes; a key that
  still can't be deleted while the account runs shows a notice with Retry.

An approval from the consent sheet, also a re-approval of an app that is already connected, queues
a revoke of the app's keys, and `BridgeController.onApproved` sweeps it at once while the account
runs (otherwise the next connect sweeps it before any listener opens), so a narrower re-approval
cuts off the app's wider key without waiting for its next connect.

Every one of these surfaces keeps FLAG_SECURE and the overlay protections. A change that widens
access keeps the arm delay.

## x86_64 emulators

Stock heart can't run on x86_64 Android emulators. Its pure-Go SQLite (`modernc.org/libc`) makes
the legacy x86_64 syscalls `lstat`, `access`, `unlink`, `mkdir`, `rmdir` and `rename`, which
Android's app seccomp filter blocks on x86_64, so heart dies with SIGSYS (or, with SIGSYS ignored,
fails with "unable to open database file") when it opens its database. arm64 isn't affected. The
fork's Android build patches libc to use the `*at` forms. Upstream:
https://gitlab.com/cznic/libc/-/issues/41.

## Building and testing

```bash
./gradlew :api-bridge:testDebugUnitTest :api-bridge-client:testDebugUnitTest
./gradlew :app:assembleDebug :api-bridge-testapp:assembleDebug
```

On an Android 15+ device or emulator, with a (local-only) account in Anytype:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk        # io.anytype.app.dev
adb install -r api-bridge-testapp/build/outputs/apk/debug/*.apk
./gradlew :api-bridge-testapp:connectedDebugAndroidTest           # drives the consent screen
```

The test app's buttons run the same flow by hand. It can pin the Anytype build's certificate:
`adb shell am start -n io.anytype.apibridge.testapp/.MainActivity --es pinned_cert <sha-256 hex>`.

### Manual checks

Run these after a change to the consent sheet, Connected apps or the controller. Start with the
test app disconnected and an account with at least one channel. In the test app, Probe connects
and prints each step; Clear empties the log.

1. Probe: `FAIL connect: Approval required`.
2. Approve, choose all channels and Read and edit, Allow. Probe: `OK connect`, the visible
   channels, `read space …: HTTP 200`, `v1 spaces: HTTP 200`.
3. Approve again, choose Only read and one channel, Allow.
   Probe at once: one visible channel and `v1 spaces: HTTP 403` (the wider key is already gone).
4. Anytype, Settings, Connected apps: the row reads `Only read · 1 channel · Last used today`.
5. Open the app, Change, choose Read and edit, Save: a spinner shows while it saves, then the toast
   `Access updated` and `Read and edit · 1 channel`. A Save tap right after the sheet opens is
   ignored (the tap gate).
6. Disconnect, confirm: the toast `API Bridge Test is disconnected` and the empty list. Probe:
   `FAIL connect: Approval required`.

The bridge's screens set FLAG_SECURE, so screenshots come out black. To take them, comment out
`FLAG_SECURE` and use `SecureFlagPolicy.SecureOff` in `ConnectedAppsActivity`,
`ConnectApprovalActivity` and `AppDetailSheets` in a local build only; never commit that. An
x86_64 emulator needs the fork's heart (see [x86_64 emulators](#x86_64-emulators)).

## Accepted loopback exposure

While any app is bound to the bridge service, heart listens on `127.0.0.1:<port>`, and any local
app can reach that port. Without a key it gets only 401/403 (and the `Anytype-Version` header);
heart's keyless pairing can't complete, because Anytype never shows the approval it needs. The
listener closes when the last binding closes, so an unapproved app that stays bound can keep it
open, but learns no key. The contract tests check that keyless REST and MCP requests get 401.

## Publishing the client library

`:api-bridge-client` is published as `io.anytype.apibridge:api-bridge-client:<version>` to the
GitHub Packages registry of `garyp/anytype-kotlin`, where `<version>` is the app's version from
`app/gradle.properties`, so the library needs no version bump of its own.

Push a tag `api-bridge-client-v<version>` (for example `api-bridge-client-v0.50.7`), and
`.github/workflows/publish-api-bridge-client.yml` tests and publishes the client. The job fails if
the tag doesn't match the app's version (`./gradlew -q :api-bridge-client:printApiBridgeClientVersion`
prints it). A version can be published only once: to publish again before the app's version
changes, add `version.versionPostfix=<n>` to `app/gradle.properties`, as for an app build.
