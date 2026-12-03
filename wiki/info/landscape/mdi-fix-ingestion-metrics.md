# Measuring historical-fix ingestion during master-data import

The `bug6362` diagnostics measure the synchronous delivery of stored GPS/sensor fixes to race listeners. They help
explain why importing another season for reused devices can notify many older races. They do not include the
subsequent database loading jobs or measure the cost of maneuver approximation directly.

## Enable before starting the import

Set this Java Util Logging logger to `FINE`:

```properties
com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics.level=FINE
```

The active logging handler must also admit `FINE` records. For example, when using the standard handlers:

```properties
java.util.logging.ConsoleHandler.level=FINE
java.util.logging.FileHandler.level=FINE
```

Keep unrelated loggers at their normal levels. For race/device details, set the metrics logger and its handler to
`FINER`. Existing per-fix device-mapping cache messages now require `FINEST`; avoid that level for a performance run.
Changing levels dynamically is supported, but keep the metrics logger enabled throughout a measured interval.

At `INFO` there is no per-listener batch-counter allocation or accumulation. When enabled, each invocation updates
plain local counters, then merges them into process-wide counters once at completion. There are no additional
workers, per-fix shared counter increments, diagnostic track queries, or diagnostic device mapping lookups.

## Log records

- `Fix ingestion cumulative ...`: process totals, emitted by a completing listener batch at most once every ten
  seconds. No timer runs while idle. These totals must **not** be summed across records.
- `Fix ingestion interval import=<UUID> phase=sensor-stream streamCompleted=<boolean> streamedFixes=<count>
  elapsedMillis=<duration> ...`: interval differences at the end of each import's streamed sensor-fix phase, including
  the final partial batch. The record is emitted from a `finally` block, so exceptional completion also reports the
  work observed before failure. `streamCompleted` means the stream reader reached its end; it is not a database
  durability verdict or completion of subsequent race loading. `elapsedMillis` includes reading, storing, and
  synchronous notifications, not the entire master-data import or background work.
- `Fix ingestion batch race=<identifier> device=<identifier> ...`: `FINER` only, one record per listener invocation,
  including failed or ineligible batches. These are batch counts, not cumulative counts.

Filter the log for `Fix ingestion interval` for a compact per-import comparison. Associate each import UUID with
the season in the existing import-start log. A first import into an empty instance can correctly show zero listener
deliveries: its races are created only after the sensor stream is stored. Later seasons then encounter the earlier
seasons' subscribed races.

## Counter interpretation

| Counter | Meaning |
| --- | --- |
| `CONSIDERED_FIXES` | Fixes iterated by eligible race listeners; counts **fix/race deliveries**, not unique stored fixes |
| `REJECTED_NO_MARK_MAPPING` | Out-of-tracking-range fixes with no possible mark mapping; normally boat/competitor/sensor devices |
| `REJECTED_MARK_SUMMARY` | Out-of-range fixes rejected after every potentially mapped mark's summary permits rejection |
| `DEVICE_MAPPING_LOOKUPS` | Actual calls to the locking-based device mapping lookup after the early filter |
| `DEVICE_MAPPING_CACHE_HITS`, `DEVICE_MAPPING_CACHE_MISSES` | Cache outcomes inside those actual lookups; a cache hit still takes the device mapping read lock |
| `SUMMARY_HITS` | Existing mark summaries reused at the first freshness check, avoiding summary reconstruction and its track read lock |
| `SUMMARY_COLD_MISSES`, `SUMMARY_STALE_MISSES` | Summary constructions because there was no cached summary, or it was no longer up-to-date |
| `LIVE_DELAY_BYPASSES` | Fixes deliberately bypassing early rejection because response generation requires the device mappings |
| `IN_RANGE_OR_UNKNOWN_START` | Filter checks left on the ordinary path by tracking bounds, including unknown start after a concurrent change |
| `MARK_FALLBACKS` | Out-of-range fixes requiring ordinary device mapping lookup because a mark prevents early rejection |
| `MISSING_MARK_TRACKS`, `SUMMARY_CHANGED_DURING_CHECK`, `NO_USABLE_IN_RANGE_FIX`, `WITHIN_RETAINED_BOUNDS` | First mark condition preventing rejection; preserve missing-track, concurrent-change, ping/boundary, and replacement behavior |
| `BATCHES`, `FAILED_BATCHES`, `INELIGIBLE_BATCHES` | Listener invocations, exceptional invocations, and invocations skipped before iteration because of stopping or unknown tracking start |

The non-mark category deliberately does not claim an actual boat/competitor mapping at that timestamp. A concurrently
removed mapping can also produce this outcome. Finding the actual target would require the device mapping lookup we
are measuring as avoided. Mark-summary rejection includes devices which could map to both marks and boats.

Summary hits/misses count **examined mark targets**, whereas rejections count a fix once per receiving race. A device
with multiple possible marks may require several summary checks. A summary hit can still fall back if its revision
changes before the second freshness check. Missing tracks do not count as cache misses because they are not cached.

For completed decisions:

```text
avoidedDeviceMappingLookups = REJECTED_NO_MARK_MAPPING + REJECTED_MARK_SUMMARY
baselineDeviceMappingLookups = DEVICE_MAPPING_LOOKUPS + avoidedDeviceMappingLookups
avoided fraction = avoidedDeviceMappingLookups / baselineDeviceMappingLookups
device mapping cache hit fraction = DEVICE_MAPPING_CACHE_HITS / (DEVICE_MAPPING_CACHE_HITS + DEVICE_MAPPING_CACHE_MISSES)
mark summary hit fraction = SUMMARY_HITS / (SUMMARY_HITS + SUMMARY_COLD_MISSES + SUMMARY_STALE_MISSES)
```

Use fractions only with a nonzero denominator. The first two values are included explicitly in every metrics record.
Failed batches retain partial counts; a fix failing before a decision can contribute to `CONSIDERED_FIXES` without
contributing to either lookup or rejection counts. Ineligible batches are not traversed merely to count their fixes.

Counters are process-wide, including concurrent live traffic and other imports. Snapshots are weakly consistent
while batches are finishing and omit batches still in progress. With sequential imports and no other producers, the
end-of-stream interval includes all synchronous notifications from that stream. Do not sum overlapping intervals or
combine interval and cumulative records. Restarting the process resets totals; turning logging off does not.

## What one run establishes

The pre-filter listener performed one device mapping lookup for every fix reaching this decision point. Therefore
`baselineDeviceMappingLookups` is the exact same-delivery call-count baseline for the completed decisions in this
run. No second run is needed to count the calls avoided by early rejection. This is not an execution of the old
version: its scheduling, subscriptions, cache-hit distribution, and contention could differ.

Do not multiply avoided calls by the average duration of the surviving lookups to claim time saved. Surviving
lookups have a different distribution, and the old version's cache hits/misses, lock contention, allocation, garbage
collection, and approximator work cannot be recovered from these counters.

## Matched performance comparison

A compatible pre-#6362 metrics downport is available on `temp/bug6362-metrics-baseline` at
`9820d4b1e76eeb97caf0fdcde42686a7e1f787c9`, based on `eclipse-main` commit
`4786bf601b7a02de13627270642ac9c1b07f12ff`, in `/home/uhl/git-sail-metrics-baseline`.
It uses the identical metrics utility and sensor-stream reporting method. Its batch/delivery counters and actual
device mapping lookup/cache counters are populated; the 12 filter-specific counters remain zero. In particular,
`LIVE_DELAY_BYPASSES=0` there means there is no early filter to bypass, not that no live-delay response was requested.
Use the same logger/handler configuration on both branches. The baseline's copy of this guide explains its scope.

1. Record both exact Git revisions. Use an `eclipse-main` revision that does not contain #6362 and retains the other
   relevant fixes; the branch name alone will cease to identify a pre-#6362 baseline after merging.
2. Start each run from equivalent isolated database state and a fresh JVM. Import the same fixed source data for
   2020, 2021, ..., 2026 in the same order. Keep the same races tracked between seasons, and wait for each import and
   its race loading to finish before starting the next. Reusing the already-populated optimized-run database for the
   baseline would measure a different workload.
3. Match heap/garbage-collector settings, machine resources, database topology, tracking/replication configuration,
   logging, and other traffic. Prefer preserved export inputs or otherwise ensure the source data does not change.
4. Record sensor-stream and full-import durations per season, CPU profiles or Java Flight Recorder recordings,
   allocation and garbage-collection statistics, and final results/fix counts. Repeat runs if comparing timings.
5. Add an identical re-import of an already-loaded season to both runs. Sequential new-season imports primarily
   exercise rejection by historical races. The scoped approximator retirement targets already-loaded races included
   in the import; make those approximators active with the same workload before both re-imports if measuring it.

Use the FINE counters first to understand the optimized run. For rigorous timing comparisons, use equivalent logging
and profiling overhead in both versions; the metrics can also be disabled for repeated timing runs.
