# Monaria, the `local` branch — agent notes

Android music app (Kotlin, Jetpack Compose) for e-ink and monochrome LCD looks. This branch is the whole Monaria UI on nothing but the device: local music, playlists and likes kept here, and what the user imports (MusicFree plugins as catalogs, LX sources for playback and lyrics).

**What this branch does not have, and must not get back:** signing in, accounts (adding, switching, removing, an account page), and the interfaces of NetEase, QQ Music and Kugou, their catalogs included. There is one account, always there: this device's own (`localUser` in `data/repo/AuthRepository.kt`).

Read first: `docs/design-spec.md` (UI rules). It is main's and also describes screens that are not here.

## How it relates to `main`

`main` (`/mnt/Storage1/projects/ink-music`) is the full app and where new work goes. Every change there that is not about accounts comes here too, by merging `main`; never merge this branch into `main`.

```bash
bash tools/local/sync-main.sh            # merges main; keeps what was deleted here deleted; lists the conflicts left
bash tools/local/sync-main.sh --check    # after resolving them: trims the texts again and looks for platform code
bash android/gw test :app:assembleLiveDebug :app:assembleFakeDebug
git commit
```

- `L10n.kt` and `Changelog.kt` are never edited here. The script takes main's and `tools/local/prune.py` leaves out what has no place on this branch. Texts only this branch has go in `L10nLocal.kt`.
- `README.md`, `AGENTS.md`, `NOTICE` and `docs/RELEASING.md` are this branch's own; the script keeps them. Look at what main changed in them and take over what applies.
- Version numbers follow main.
- `tools/local/guard.sh` fails on names and hosts of the platforms. If main brings a new one, delete the code and add the name there.
- Platform names (`Platform`, id ranges, `platformOf`, `lxKey`) stay: LX scripts and MusicFree plugins name the platform a song's id belongs to, and a backup of the full app contains such songs.
- UI for things only an account can offer (daily mix, radio, heart mode, listening ranking, comments, following) stays in the code and is hidden, because no catalog here has the `Feature`. Keep it as main has it: that is what makes merging easy. Do not turn it on.
- The backup format is main's. A backup made with either app can be restored in the other.

## Build

- Always run Gradle through `bash android/gw <tasks>` (it sets JDK 17 and the SDK, and keeps every build cache on the local disk at `~/.cache/ink-music-build/<checkout>/`). The repo lives on a network share; never put build output, caches or downloads inside the repo.
- Flavors: `fake` binds every contract interface to `:core:testing` sample data; `live` binds them to the real backend (`android/app/src/live/kotlin/ink/music/di/`).
- Packages: `ink.music.local` and `ink.music.local.fake`. They install next to the full app and share nothing with it.
- The machine has only ~5 GB RAM. Never run two Gradle builds at once, and stop with `bash android/gw --stop` when done. Exit code 137 is an out-of-memory kill.
- A shared Waydroid device is reachable over `ssh arch`; see `docs/RELEASING.md` and `tools/perf/README.md`.

## Rules

- Third-party scripts and plugins are untrusted. They run only in the app's isolated process; never bundle, commit or run one elsewhere.
- Never commit secrets, `local.properties` or build output.
