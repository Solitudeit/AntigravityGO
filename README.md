# Antigravity GO

Local Ubuntu 24.04 + [`agy`](https://antigravity.google) ACP agent on Android,
reaching the guest through `proot` with no root requirement.

```
Flutter UI  <->  MethodChannel/EventChannel  <->  Kotlin host  <->  proot  <->  agy acp
```

## Why this repository exists

The shipped APK could render its UI but never became usable, for two
independent reasons:

1. **agy refuses OAuth over ACP.** Asking for `oauth-personal` through the
   `authenticate` method returns
   `No browser is available here ... Run 'agy acp --login' in a terminal`.
   agy's Google login is terminal-shaped: it prints a URL, the human approves,
   and the code is written back to stdin. Nothing in the original app did that,
   so the OAuth button could never succeed.
2. **Nothing injected the proxy.** On a device that only reaches Google through
   a local HTTP proxy, `agy` must be started with `HTTPS_PROXY` set, or both the
   token exchange and every model call time out.

This tree fixes both, and keeps the original Flutter UI untouched.

## What is original, what is new

| Part | Origin |
|---|---|
| `orig/libapp.so`, `orig/flutter_assets/` | byte-for-byte from the shipped APK |
| `android/app/src/main/jniLibs/*` | byte-for-byte from the shipped APK |
| `android/app/src/main/assets/runtime/rootfs.tar.xz` | byte-for-byte from the shipped APK |
| Kotlin layer (`*.kt`) | rewritten |
| `auth/OAuthLoginActivity.kt` | new |

Because the MethodChannel contract (`io.github.agy.app/runtime` +
`/events`) is reproduced exactly, the Dart side is unaware that Kotlin was
replaced.

## Login flow

`authenticate("oauth-personal")` now:

1. spawns `agy acp --login` inside the rootfs
2. scrapes the `https://accounts.google.com/...` URL it prints
3. opens `OAuthLoginActivity`, which loads it in a WebView and intercepts the
   `antigravity.google/oauth-callback?code=...` redirect
4. writes the code back to the child's stdin
5. waits for `Logged in as <email>`, then restarts the agent so it picks up the
   token

If Google refuses the embedded user agent, the same screen offers
"Open in browser" plus a paste field for the callback URL.

## Build

CI only, on GitHub hosted runners:

```
Actions -> apk -> Run workflow
```

Artifact: `agy-apk-arm64-v8a`.

Set `AGY_MAVEN_MIRRORS=0` on CI (already done). Locally the Gradle files
prepend Aliyun mirrors when the variable is absent.

## Deliberate constraints

- `targetSdk = 28` — API 29+ SELinux forbids executing a packaged binary from
  the app data dir; 28 is what makes rootless proot work.
- `jniLibs.useLegacyPackaging = true` — `libproot.so` and `libproot-loader.so`
  must exist as real files in `nativeLibraryDir`.
- `noCompress += ["xz"]` — the rootfs is streamed by the installer; compressing
  it twice wastes memory and time.
- `DataExportProvider` keeps `root/.gemini`, `root/.ssh` and friends blocked by
  default, resolves symlinks with guest semantics, and never removes top-level
  directories.
