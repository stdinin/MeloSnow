# LX runtime parity — QA report

## Scope and baseline

Branch: `feat/lx-runtime-parity`. This is an incremental follow-up to PR #8, based on `feat/lx-playback-stability` at `f9266964bc3e14086ecd7672bf0c7a004eaeae9c`. PR #8 was still open when the branch was created; stacking avoids duplicating its runtime changes. Review #8 first, then integrate/retest against the latest main. No change to main, public catalog, collection imports, signing or tablet navigation. The existing QuickJS runtime, source management screen, playback resolution and Media3 remain in place. No third-party protected media was fetched or played.

References: [LX desktop user API preload](https://github.com/lyswhut/lx-music-desktop/blob/master/src/main/modules/userApi/renderer/preload.js), [LX mobile](https://github.com/lyswhut/lx-music-mobile), [PR #8](https://github.com/stdinin/MeloSnow/pull/8) and its [stability report](lx-playback-stability.md). Protocol behavior, not private service endpoints, is the compatibility target.

## Independent changes

| Commit | Change |
| --- | --- |
| 851741a | Managed source files: unique IDs, staged complete writes, bounded read, retirement of excess/orphaned managed files and sessions. |
| 37b3902 | Shared HTTP executor: four workers, 64 waiting tasks; cancellation removes queued work; saturation becomes a script error callback. |
| c1c4b83 | Monotonic timer deadlines, ordered dispatch, cancellation, 1,024-timer cap. |
| 16ce7b5 | Explicit source replacement via the existing import dialog, preserving order and enabled state; new identity invalidates old caches. |
| 2454d58 | Configuration generations and concurrent runtime admission checks; disable/re-enable, consent and membership changes invalidate stale results. |
| e55bd7a | Correct JNI HTTP saturation fixture to inspect the raw action result. |
| d36decc | Redacted diagnostics, bounded validated update notices; no automatic download/execution. |
| 3343f9d | Check native IDs for artwork/lyric actions as well as playback; reject foreign Migu metadata; all five platform fixture mappings. |
| 7876b08 | Extend real resolver Android fixture for disable/re-enable cache invalidation. |

## Platform mapping matrix

All rows refer to synthetic metadata, not real service playback or a claim that a script supports every quality on a platform.

| LX code | Native identity / metadata checked | JVM mapping | Authorized online playback |
| --- | --- | --- | --- |
| wy | Numeric original track ID; songmid, interval, quality | Pass | Not run |
| tx | Original song MID, media MID, numeric song ID | Pass | Not run |
| kw | Numeric ID / MUSIC_ prefix | Pass | Not run |
| kg | Native hash, audio and album audio IDs, album ID, per-quality hash and size | Pass | Not run |
| mg | Catalog composite song ID/copyright ID, typed metadata, lyric address fields; reject foreign-platform metadata | Pass | Not run |

## Protocol and operational checks

| Area | Result / validation boundary |
| --- | --- |
| Import, update, enable, disable, reorder | File lifecycle and replacement plan JVM tests pass; Android source store fixture added. Update is explicit/on demand (select file or URL); preserves order and enabled state. Input recognition alone is not a complete script execution test. No automatic updates. |
| JS initialization, registration and capability checks | Retain existing protocol and PR #8 lifecycle tests. Session admission revoked before/during loading: JVM pass. Existing and new Android fixtures need execution on device. |
| HTTP requests, JSON/binary/encoding/crypto | Preserve existing bridge and PR #8 JNI JSON/binary fixtures. Queue saturation, cancellation and response limits tested on JVM. No claim of exhaustive crypto/API parity. |
| Timeout, cancellation, isolation and cleanup | Existing request/init timeouts plus bounded worker and timer queues, cancellation, session retirement tested on JVM. Hard interruption of arbitrary synchronous native/JS loops and native crash isolation not established. |
| Quality, request headers, authorization | Native quality mapping passes synthetic fixtures. Prior Android fixture tests allowed request headers and removal of unrelated credentials; configuration invalidation regression added. No membership/authorization restrictions relaxed. |
| Playback failure and caching | Existing resolution ticket and link invalidation path retained. New revision isolates old configuration responses; actual resolver disable/re-enable fixture added. |
| Seek, quick switch, pause/resume | Media3 local synthetic PCM fixture inherited from #8, including 24 quick seeks, pause/resume and queue operations. Instrumentation execution pending. |
| Lock screen, background service, audio focus | Real-device tests pending; not validated by JVM or build success. |
| Diagnostics | Origin-only endpoint summaries, known response field names and numeric code; do not log arbitrary script console content, signed URL path/query, credentials or response values. Update notice sanitization JVM pass. |
| Long playback and resource consumption | Queue, timer and managed source limits; #8 optional 30-minute synthetic playback fixture not executed. No measured memory/CPU/leak claim. |

## Tests executed

Targeted standalone Kotlin/JUnit runs (Kotlin 2.2.21, JUnit 4.13.2) against the touched pure JVM classes; protocol/mapping tests compile the relevant pinned model, contract and mapping helpers. Seven groups, 33 tests successful, zero failures:

- Source storage and input boundaries: 5/5
- HTTP pool, cancellation and response buffers: 8/8
- Timer queue: 3/3
- Source replacement plan: 3/3
- Configuration generation and session concurrency: 7/7
- Diagnostic and update policy: 3/3
- Native five-platform track contract: 4/4

Targeted patch replay: five patched files (runtime, store, resolver, authorization store, existing provider service UI) applied in order against fetched pinned upstream source; generated contents matched the prepared files. This is not a full local Android build.

Full Android CI [#213](https://github.com/stdinin/MeloSnow/actions/runs/52301703357) succeeded at `d36decc`: checked build/JVM tests step, branch preview APK step and logs including successful `compileDebugAndroidTestKotlin`. The subsequent [#227](https://github.com/stdinin/MeloSnow/actions/runs/52322970261) at `7876b08` was queued when recorded; see the latest branch Actions run for final status. CI jobs are not device instrumentation runs.

## Remaining acceptance work

- Run the latest full Android workflow to completion and integrate with current main after PR #8.
- Run isolated device QA package on Xiaomi 13 and Redmi Pad Pro; execute the JNI saturation, replacement, actual resolver and Media3 fixtures.
- Test service background/lock screen/audio focus transitions (including Bluetooth and interruptions), unstable connectivity and optional 30-minute local soak with memory profiling.
- Only use explicitly authorized media if testing real playback; the successful source initialization from PR #8 is not proof of playable audio.
- A script that passes static import recognition can still fail initialization. File write and preferences update are not one crash-atomic transaction; source rollback after such a failure or process interruption is not guaranteed.
- Compatibility is partial, not a guarantee for every third-party script or every API in LX mobile/desktop.
