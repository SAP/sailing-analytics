package com.sap.sailing.domain.racelog.tracking;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Diagnostic counts for synchronous sensor-store deliveries to race listeners, particularly when master-data import
 * sends historical fixes to races that still subscribe to reused devices. Enable this class's logger at {@link Level#FINE}
 * before importing. Counts describe fix/race deliveries, not distinct stored fixes: one fix delivered to ten races can
 * avoid ten device mapping lookups. Database loading jobs are not included.
 * <p>
 * Each listener invocation owns a {@link Batch} and updates plain counters. Only its completion merges counts into
 * process-wide adders. There are no per-fix shared counter updates, additional workers, or diagnostic device mapping
 * lookups. At FINE, completing batches emit cumulative process totals at most once every ten seconds; an importer can
 * use {@link #snapshot()} and {@link #logSince(Snapshot, String)} to report a final interval, including its tail.
 * FINER additionally logs each batch with its race and device. Enable the logger and its handler, and avoid enabling
 * unrelated per-fix loggers when measuring performance.
 * <p>
 * The same-delivery pre-filter baseline is actual device mapping lookups plus early rejections. It measures avoided
 * calls, not their hypothetical cache hits, lock contention, CPU time, or the effect of suspending approximators.
 * Snapshots include completed or failed batches only, and are weakly consistent while other threads merge batches.
 * Interval differences are process-wide, so concurrent imports/live traffic contribute too. Keep logging enabled for
 * the whole measurement interval; disabling it does not reset totals.
 */
public class FixIngestionMetrics {
    private static final Logger logger = Logger.getLogger(FixIngestionMetrics.class.getName());
    private static final Counter[] counters = Counter.values();
    private static final LongAdder[] totals = createTotals();
    private static final AtomicLong lastReportNanos = new AtomicLong(System.nanoTime());
    private static final long reportIntervalNanos = TimeUnit.SECONDS.toNanos(/* duration */ 10);

    /**
     * Rejection counters count fixes once per receiving race, even for a device with several possible marks.
     * Summary counters instead count examined mark targets. A summary hit means reuse at the first freshness check;
     * a subsequent concurrent change can still require conservative fallback. The non-mark category includes boat,
     * competitor and sensor devices, and devices whose last mapping was concurrently removed; determining an actual
     * time-dependent target would defeat the avoided device mapping lookup.
     */
    public enum Counter {
        /**
         * Instrumented {@link FixReceivedListener} invocations, each delivering one device's batch to one race.
         * Includes empty, failed, and ineligible invocations; one store batch delivered to several races counts once
         * for each receiving race. Totals are published when the invocation finishes.
         */
        BATCHES,

        /**
         * Invocations that leave fix processing exceptionally. Their completed decisions and other partial counts
         * are still retained, so this is a subset of {@link #BATCHES}, not a count of rejected or malformed fixes.
         */
        FAILED_BATCHES,

        /**
         * Invocations skipped before iterating their fixes because preemptive stopping was requested or the race's
         * start of tracking was unknown. They contribute to {@link #BATCHES}, but not {@link #CONSIDERED_FIXES}; the
         * iterable is not traversed merely to count the fixes that the listener would otherwise ignore.
         */
        INELIGIBLE_BATCHES,

        /**
         * Fixes reached while iterating an eligible listener invocation, counted once per receiving race before
         * reading the fix's timestamp. Includes early rejections and live-delay bypasses. An exception before a
         * decision can leave this count greater than the sum of rejected fixes and device mapping lookups.
         */
        CONSIDERED_FIXES,

        /**
         * Out-of-tracking-range fixes rejected because the device has no possible mark mapping in the race's
         * snapshot. This normally covers boat, competitor, and sensor devices, but also a concurrently removed last
         * mapping. It does not establish an actual time-dependent competitor mapping. Each rejection avoids one
         * device mapping lookup for this race.
         */
        REJECTED_NO_MARK_MAPPING,

        /**
         * Out-of-tracking-range fixes rejected because every potentially mapped mark has usable in-range data and
         * the incoming timestamp is strictly outside that mark's retained raw-fix bounds. Counts once per fix/race
         * delivery, even when several mark summaries were examined, and avoids one device mapping lookup.
         */
        REJECTED_MARK_SUMMARY,

        /**
         * Calls entering the ordinary, time-dependent device mapping lookup after filtering or a live-delay bypass.
         * Counts attempted lookups, not mappings found or fixes inserted. Even a {@link #DEVICE_MAPPING_CACHE_HITS
         * cache hit} requires the device mapping read lock; this count excludes both early-rejection categories.
         */
        DEVICE_MAPPING_LOOKUPS,

        /**
         * Considered fixes for which live-delay reporting was requested, so early rejection is bypassed. Response
         * generation needs the device mappings even when a fix will not be inserted. These fixes contribute to
         * {@link #CONSIDERED_FIXES}, but do not exercise the mark-summary cache or either early-rejection category.
         */
        LIVE_DELAY_BYPASSES,

        /**
         * Filter checks that cannot establish that the timestamp lies outside the race's tracking interval. This
         * includes fixes at its inclusive boundaries, within an open-ended interval, or with an unknown start after
         * a concurrent tracking-bound change. Ordinary processing remains necessary; insertion is not implied.
         */
        IN_RANGE_OR_UNKNOWN_START,

        /**
         * Out-of-tracking-range fixes retained for ordinary processing because at least one potentially mapped mark
         * prevents early rejection. Counts once per fix/race delivery. The first blocking mark contributes a reason
         * through {@link #MISSING_MARK_TRACKS}, {@link #SUMMARY_CHANGED_DURING_CHECK},
         * {@link #NO_USABLE_IN_RANGE_FIX}, or {@link #WITHIN_RETAINED_BOUNDS}.
         */
        MARK_FALLBACKS,

        /**
         * Examined mark targets whose cached summary passes the first freshness check, avoiding reconstruction and
         * its track read lock. Several targets can be checked for one fix. A hit does not guarantee rejection: the
         * summary's contents may require fallback, or a later change may cause {@link #SUMMARY_CHANGED_DURING_CHECK}.
         */
        SUMMARY_HITS,

        /**
         * Examined mark targets with an existing track but no cached summary, causing summary construction to be
         * attempted under the track's read lock. Missing tracks are counted separately by {@link #MISSING_MARK_TRACKS}
         * and are not cached. This count is recorded before construction, including when construction later fails.
         */
        SUMMARY_COLD_MISSES,

        /**
         * Examined mark targets whose cached summary is no longer up-to-date, causing reconstruction to be attempted.
         * Changes to track identity, fixes-and-validity revision, speed-averaging interval, or tracking bounds can
         * produce this outcome. Unlike {@link #SUMMARY_COLD_MISSES}, a summary was already present in the cache.
         */
        SUMMARY_STALE_MISSES,

        /**
         * Out-of-range checks that encounter a potentially mapped mark with no track. Examination stops at that
         * mark and ordinary device mapping lookup remains necessary, allowing the normal path to create its track.
         * Contributes one reason to {@link #MARK_FALLBACKS}, rather than a mark-summary cache miss.
         */
        MISSING_MARK_TRACKS,

        /**
         * Mark summaries that fail the second freshness check immediately before their rejection decision, after
         * reuse or reconstruction. A concurrent fix write, validity reset, or other compared-input change therefore
         * forces conservative ordinary processing and contributes one reason to {@link #MARK_FALLBACKS}.
         */
        SUMMARY_CHANGED_DURING_CHECK,

        /**
         * Up-to-date mark summaries without a usable fix inside the tracking interval. The track may be empty,
         * contain only out-of-range pings, or have in-range raw fixes excluded by validity checks. Ordinary processing
         * must preserve the opportunity to improve a boundary/fallback position; this is a {@link #MARK_FALLBACKS}
         * reason, not an instruction to accept the incoming fix.
         */
        NO_USABLE_IN_RANGE_FIX,

        /**
         * Up-to-date summaries with usable in-range data that still cannot establish that the incoming timestamp is
         * strictly outside the retained raw-fix bounds. Keeping timestamps at or between those bounds on the ordinary
         * path preserves replacement of previously accepted fixes, including out-of-range fixes, and conservatively
         * handles gaps between them. Contributes one reason to {@link #MARK_FALLBACKS}.
         */
        WITHIN_RETAINED_BOUNDS,

        /**
         * Actual device mapping lookups whose cached time range includes the incoming timestamp, allowing reuse of
         * the cached mappings. The lookup still holds the device mapping read lock and invokes the applicable
         * callbacks. This is independent of {@link #SUMMARY_HITS}, which concerns the earlier mark-track filter.
         */
        DEVICE_MAPPING_CACHE_HITS,

        /**
         * Actual device mapping lookups without a cached range covering the incoming timestamp. The ordinary path
         * examines the device's mappings and may schedule a cache update. A miss can find no applicable mapping and
         * need not produce a cache entry; it does not by itself mean that a fix was accepted or rejected.
         */
        DEVICE_MAPPING_CACHE_MISSES
    }

    private static LongAdder[] createTotals() {
        final LongAdder[] result = new LongAdder[counters.length];
        for (int i = 0; i < result.length; i++) {
            result[i] = new LongAdder();
        }
        return result;
    }

    /** Returns null when disabled; callers must retain this decision for the entire listener invocation. */
    public static Batch startBatch() {
        return logger.isLoggable(Level.FINE) ? new Batch() : null;
    }

    /** Returns null when disabled, otherwise a process-wide snapshot without resetting shared counters. */
    public static Snapshot snapshot() {
        Snapshot result = null;
        if (logger.isLoggable(Level.FINE)) {
            final long[] values = new long[counters.length];
            for (int i = 0; i < values.length; i++) {
                values[i] = totals[i].sum();
            }
            result = new Snapshot(values);
        }
        return result;
    }

    /**
     * Emits interval counts at FINE, for example at the end of the streamed sensor-fix phase of an import. Call from
     * a finally block to retain partial results on failure, with the import identifier and outcome in {@code context}.
     * Neither snapshotting nor reporting acquires race, track, or device mapping locks.
     */
    public static void logSince(final Snapshot before, final String context) {
        final Snapshot after = before == null ? null : snapshot();
        if (after != null) {
            logger.fine("Fix ingestion interval " + context + " " + after.since(before));
        }
    }

    /** Thread-confined counters, passed explicitly through filtering and synchronous device mapping callbacks. */
    public static class Batch {
        private final long[] values = new long[counters.length];

        private Batch() {
            increment(Counter.BATCHES);
        }

        public void increment(final Counter counter) {
            values[counter.ordinal()]++;
        }

        /**
         * Call exactly once in the listener's finally block, after device mapping and track locks have been released.
         * Counts completed decisions even if a later callback failed. Logging does not retain the race or device.
         */
        public void finish(final Object raceIdentifier, final Object device, final boolean completed) {
            if (!completed) {
                increment(Counter.FAILED_BATCHES);
            }
            for (int i = 0; i < values.length; i++) {
                if (values[i] != 0) {
                    totals[i].add(values[i]);
                }
            }
            if (logger.isLoggable(Level.FINER)) {
                logger.finer("Fix ingestion batch race=" + raceIdentifier + " device=" + device + " "
                        + new Snapshot(values));
            }
            final long now = System.nanoTime();
            final long previous = lastReportNanos.get();
            if (now - previous >= reportIntervalNanos && lastReportNanos.compareAndSet(previous, now)) {
                logger.fine(() -> "Fix ingestion cumulative " + snapshot());
            }
        }
    }

    /** Immutable counters; differences are exact once all contributing listener invocations have finished. */
    public static class Snapshot {
        private final long[] values;

        private Snapshot(final long[] values) {
            this.values = values;
        }

        public long get(final Counter counter) {
            return values[counter.ordinal()];
        }

        public Snapshot since(final Snapshot before) {
            final long[] difference = new long[values.length];
            for (int i = 0; i < values.length; i++) {
                difference[i] = values[i] - before.values[i];
            }
            return new Snapshot(difference);
        }

        @Override
        public String toString() {
            final StringBuilder result = new StringBuilder();
            for (final Counter counter : counters) {
                result.append(counter).append('=').append(get(counter)).append(' ');
            }
            final long avoided = get(Counter.REJECTED_NO_MARK_MAPPING) + get(Counter.REJECTED_MARK_SUMMARY);
            result.append("avoidedDeviceMappingLookups=").append(avoided)
                    .append(" baselineDeviceMappingLookups=").append(avoided + get(Counter.DEVICE_MAPPING_LOOKUPS));
            return result.toString();
        }
    }
}
