# Performance handoff: ink effects (state after v0.24.2, 2026-12-05)

Read `AGENTS.md` first (ownership, build, NetEase rules). This folder holds the tools used for the performance work so
far, plus what is known. Line numbers below are as of commit 95646f3 and will drift.

## Search and lyric drag follow-up (2026-12-07)

- On perf/search-lyrics, trending rows are lazy; the loading morph is limited to the first row and the remaining visible rows use the existing staggered entrance. Search query and category changes publish selection and an animated loading slot without the old PageSwap capture/readiness wait.
- Lyric blur keeps its existing shader, curve, quantized levels and clip reach. Prepare effect instances off the UI thread after the first frame and reuse quantized clip shapes. This is a candidate fix for allocation/creation work during the blur ramp, not a measured attribution.
- Verify before merging: compare a cold/warm drag and release on a phone with theme A, and run search with both a normal and delayed response plus rapid type switches. Record slow motion and frame timing separately for hot-list entry and lyric dragging; verify the marks/animations still appear and leave. The Windows session could not run the repository wrapper (flock missing); the documented build host alias did not resolve.

## The problem

The user: when several ink effects play at once the app stutters, and touches stall and stop following the finger (不跟手).
Named cases:
1. the search tab's hot list (热搜榜): a block of text appears with the grain effect;
2. several covers loading at once (home page, playlists);
3. comments loading.

## Rules (from the user; not negotiable)

- **Optimise without changing what is drawn**: "在不影响效果的前提下优化", "优化性能的时候不能影响效果，也不要改出更多的bug".
  An optimisation must be pixel-identical (see "Verifying a change"). A change that looks "about the same" is not acceptable.
- Testing means slow-motion recordings of the real scenarios (`docs/design-spec.md` §8.19), not stress tests. Also check
  the live build against the real API (anonymous only).
- Do not optimise an animation away. Every drawer/sheet content change must animate; cache→fresh changes must animate; deleted
  rows and the count-in must animate.
- Gradle only through `bash android/gw`, one build at a time (the machine has ~5 GB RAM), then `bash android/gw --stop`.
  Don't edit sources while a build runs.
- The harness patch (below) is for measuring only. Never commit or ship it.

## Where it stands

v0.24.1 limited each effect layer to the area its grains can reach (design-spec rule 25). v0.24.2 made the morph shader do
less for identical output (rule 26):
- no effect while an arriving morph is still fully transparent (the first ~31%);
- per-pixel work computed once in `main()`;
- per-element checks skipped far from every element;
- packed uniforms.

Waydroid renders with SwiftShader (on the CPU), so absolute GPU times are much worse than on a phone. Compare builds, not
devices. Transition numbers vary a lot between runs: take at least 3 runs.

| Measurement (fake release build) | 0.24.1 | 0.24.2 |
|---|---|---|
| Search tab, every morph held at t = 0.45: GPU per frame p50, normal | 191–215 ms | 113–161 ms |
| … shader only / blur only / no effect | 150 / 66 / 17 ms | 64 / 64 / 17 ms |
| Real change to the search tab: total of frames with GPU > 100 ms | 1526 ms (1 run) | 628–1019 ms (4 runs) |
| … worst input lateness ("late", see `frames.py`) | 475 ms (1 run) | 236–473 ms (3 of 4 runs ≤ 264) |
| Comments loading: total of frames with GPU > 100 ms | not measured | 498–1412 ms (6 runs) |
| … worst input lateness | not measured | 257–716 ms |
| Comments loading with every morph effect off (harness bits 4) | — | 448–450 ms; late 299–337 ms (2 runs) |

Case 2 (several covers) has not been measured. `slow.py home` records it; there is no framestats script for it yet.

## Where the time goes

- **Main thread waiting on the GPU.** On Waydroid the main thread spends the effect time blocked in
  `HardwareRenderer.nSyncAndDrawFrame`, waiting for the RenderThread. Compose's own main-thread work is small (~300 ms of
  6.5 s in a profile). Touch stalls come from GPU cost per frame: a heavy GPU frame makes the next frame late.
- **Freeze snapshot.** `Freeze.run` (`android/ui/theme/.../Refresh.kt:159`) calls `screen.toImageBitmap()` (line 166). That
  is a synchronous `nCreateHardwareBitmap` on the main thread, 120–170 ms on Waydroid, at every page change, before the scan
  starts. It is unchanged so far. Any fix must freeze exactly the same picture.
- **Comments page.**
  - Each row is `LeavingRow(r) { Appear(enabled = fresh) { row } }` (`ui/screens/.../Social.kt:152`), so every row has its
    own morph layer. The avatar or cover inside a row runs its own entrance on top.
  - With effects off, heavy frames are still ~450 ms, so a large part is not the ink. Most of that is the Freeze snapshot,
    plus the list's first layout (LazyColumn measure ~100 ms, initial composition ~55 ms in one profile).
- **Search hot list.**
  - `Loading(hot)` (`ui/screens/.../Pages.kt:623`) is one `Refresh` over a column of up to 20 rows, so it is one large
    morph layer. Up to 16 text elements register as parts; the rest dissolve in place.
  - `Loading` (Pages.kt:170) animates with `AnimatedContent` and a `SizeTransform`, so the column is laid out again every
    frame while the size animates.
- **Blur.** In the morph, a blur is chained after the shader. With the shader halved, the blur is now about half of the
  effect's GPU cost (64 ms each at t = 0.45 on the search tab). A cheaper blur that changes pixels is not allowed.
- **Pre-existing shader issue (left alone on purpose).** The per-part search margin in `MORPH` (Refresh.kt:543) ignores the
  jolt shift `motion.zw`. Under a hard shake a few grains are not drawn. Fixing it changes pixels, so ask the user first.

Other code to know (all in `android/ui/theme/src/main/kotlin/ink/music/ui/theme/Refresh.kt` unless noted):

| Code | Location |
|---|---|
| `inkMorph` | :880 |
| `grainFade` | :1078 |
| `Appear` | :1258 |
| `LeavingRow` | :1389 |
| `inkGather` / `inkScatter` | :1407 / :1410 |
| `Cover` | `ui/screens/.../Common.kt:662` |

## Verifying a change

1. **Unit tests:** `bash android/gw test`.
2. **Pixel identity, fixed t.**
   - Build a fake release with the harness for the baseline and again for your change.
   - Run `bash tools/perf/measure.sh fx <dir>` on each, then `python3 tools/perf/fxcmp.py <new dir> <baseline dir>`.
   - Step 1 must come out as `[0, 0, 0, 0]`. The only allowed difference is live content such as the mini player's progress
     line (rows ~1518–1520).
3. **Shader (SkSL) changes:** compare old and new byte for byte on a Skia CPU renderer. Cover:
   - parts 0/1/4/16, overlapping boxes, marked (picture) alpha;
   - arriving and leaving, t near the arrival cutoff (0.8);
   - motion on with both depth signs.

   Codex did this for v0.24.2 (320 frame pairs, 0 bytes different); ask it to do the same.
4. **Slow motion on the live build:** `python3 tools/perf/slow.py search|comments|home|tap`. Look at the frames, then
   delete the mp4 and the frames.
5. **Frame times:** `bash tools/perf/measure.sh search|comments` at least 3 times before and after.

## Setup

**Build and APKs**
- Run `bash android/gw :app:assembleFakeRelease` (or `:app:assembleLiveRelease`). Measure release builds only.
- APK: `~/.cache/ink-music-build/ink-music/app/outputs/apk/<flavor>/release/app-<flavor>-release.apk`.
- R8 mapping, needed by `mtrace.py` and from the same build as the installed APK:
  `~/.cache/ink-music-build/ink-music/app/outputs/mapping/<flavor>Release/mapping.txt`.
- The JDK, SDK and build caches exist only on this Linux machine (`~/Android`, `~/.cache`). The repo can be read from the
  Windows share (`D:\Claude\projects\ink-music`) but not built there.

**Device: Waydroid on VM103 (`ssh arch`, ArchNiri)**
- Android SDK 36, `wm size 900x1800`. The scripts' tap coordinates assume that size:
  - tabs: 发现 (174,1701), 搜索 (450,1701);
  - mini player → player: (300,1572);
  - player's comments button: (354,1650).
- `ink.music` is the live build and `ink.music.fake` the fake build.
- Install with `bash tools/perf/wd.sh install <apk>`.
- The fake build always has sample data (a queued track, comments), so it is the stable one to time.
- **It is shared with other projects.**
  - Don't disable the package verifier.
  - Don't force-stop other apps (`ink.music` and `ink.music.fake` are fine).
  - In `/data/local/tmp`, only delete the files these tools create. They delete their own: `xs_*`, `xsf_*`, `ps1*`, `pc*`,
    `run.sh`, `ink.apk`, `ui.xml`, `s_*.mp4`.
- **Restore afterwards:**
  - `settings put global animator_duration_scale 1`
  - `wm size 900x1800`
  - `settings put system font_scale 1.0`
  - remove `/sdcard/Android/data/ink.music.fake/files/perf.txt`
  - if you granted `SYSTEM_ALERT_WINDOW` to `ink.music.fake`, run `appops set ink.music.fake SYSTEM_ALERT_WINDOW default`.
    Leave `ink.music`'s grant alone: the user gave it.
- An Android emulator on the Windows host does not work: it has no hypervisor driver. Don't install drivers there.

**Files**
- Scratch goes to `$PERF_OUT`, default `/tmp/ink-perf`, on local disk.
- Anything to keep goes under `/mnt/Storage1/outputs/ink-music/`. If `/mnt/Storage1` is not mounted, stop and report.
- Never put build output or recordings in the repo.

## Tools in this folder

| File | What it does |
|---|---|
| `wd.sh` | Waydroid over ssh: `install <apk>`, `sh '<cmd>'` (no quotes or parentheses inside; use `run` for those), `run <script>`, `pull <name> <local>` |
| `measure.sh` | `fx` / `search` / `comments` / `comments-noeffect [outdir]`: runs a `device/` script, pulls its files, deletes them on the device, prints the summary |
| `device/fx_search.sh` | fixed t = 0.45 on the search tab: screenshot + framestats for bits 0, 1, 2, 4, 0 (harness build) |
| `device/ps1.sh` | real change to the search tab: method trace + framestats |
| `device/pc.sh` | comments loading: framestats, before/after screenshots |
| `frames.py` | framestats summary; `--heavy` lists (ms, GPU ms, late ms) of heavy frames |
| `mtrace.py` | main-thread inclusive/self time from a method trace, de-obfuscated; `--under NAME [depth]` for what runs under a frame |
| `fxcmp.py` | GPU p50 per drawing mode and pixel diffs for `measure.sh fx` output, optionally against a baseline |
| `slow.py`, `rec.py`, `ui.py` | slow-motion recordings on the live build (screenrecord → frames); tap by text via uiautomator |
| `mont.sh` | contact sheet of images, for looking at many frames at once |
| `morph-harness.patch` | the fixed-t harness (below) |
| `../codex/codex-run.sh` | launch or resume a Codex run in the backend worktree |

### Fixed-t harness

`git apply tools/perf/morph-harness.patch` adds `MorphDebug` to Refresh.kt and a `perf.txt` poller to the fake build's
`FakeBindings.kt`. `/sdcard/Android/data/ink.music.fake/files/perf.txt` holds `bits [t]`:
- `t` (0..1) holds every ink morph at that point and redraws it every frame, so it can be timed;
- `bits` 1 = blur only, 2 = shader only, 4 = no morph effect.

Set t **before** opening the page: a layer that has already settled never reads it again. Build the fake release,
install, measure, then `git apply -R tools/perf/morph-harness.patch` before committing anything.

## Codex and shipping

See [the release guide](../../docs/RELEASING.md) for the launcher, worktrees, builds and Waydroid rules.
