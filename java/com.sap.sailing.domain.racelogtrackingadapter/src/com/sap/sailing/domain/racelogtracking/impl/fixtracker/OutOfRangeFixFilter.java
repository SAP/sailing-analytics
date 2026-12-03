package com.sap.sailing.domain.racelogtracking.impl.fixtracker;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.sap.sailing.domain.base.Mark;
import com.sap.sailing.domain.common.DeviceIdentifier;
import com.sap.sailing.domain.common.tracking.GPSFix;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics.Batch;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics.Counter;
import com.sap.sailing.domain.racelog.tracking.FixReceivedListener;
import com.sap.sailing.domain.racelog.tracking.SensorFixStore;
import com.sap.sailing.domain.racelogtracking.impl.fixtracker.RegattaLogDeviceMappings.MarkCandidatesForDevice;
import com.sap.sailing.domain.tracking.DynamicTrackedRace;
import com.sap.sailing.domain.tracking.GPSFixTrack;
import com.sap.sse.common.TimePoint;

/**
 * Helps {@link FixLoaderAndTracker} avoid processing newly received fixes that cannot contribute to its race's tracks.
 * A loaded race may remain subscribed to a device's fixes through a {@link FixReceivedListener} on the
 * {@link SensorFixStore}, even when that device is subsequently used for other races. Storing a large number of fixes,
 * for example during a master-data import, can therefore notify many already-loaded races for which those fixes are
 * irrelevant. This filter lets the listener reject such fixes before the time-dependent device mapping lookup in
 * {@link RegattaLogDeviceMappings#forEachMappingOfDeviceIncludingTimePoint(DeviceIdentifier, TimePoint, java.util.function.Consumer)}
 * and the subsequent examination of individual tracks.
 * <p>
 * For competitor tracks, the race's {@link DynamicTrackedRace#getStartOfTracking() start of tracking} and
 * {@link DynamicTrackedRace#getEndOfTracking() end of tracking} delimit the fixes to accept. Marks require additional
 * care: a {@link Mark} may have a continuously reporting tracker, but its position can also be recorded by a single GPS
 * fix when someone "pings" it. A mark pinged before the first race of a day is not necessarily pinged again for each
 * subsequent race unless it has moved. The recorded position is assumed to remain applicable until a new ping supplies
 * a replacement. Consequently, the absence of a fix within a race's tracking interval does not mean that the mark's
 * position is unknown; a fix outside that interval may be the only available evidence of its position.
 * <p>
 * {@link FixLoaderAndTracker} implements this fallback by accepting fixes outside the tracking interval when a mark has
 * no usable fix inside it. An empty track can receive its first fix, and later arrivals can improve the fallback by
 * being closer to the start of tracking from before it, or closer to the end of tracking from after it. For example, a
 * morning ping may supply a mark's position for an afternoon race, while a subsequently received ping just before that
 * race can provide a better fallback. Fixes already loaded are retained, and a fix at an existing timestamp may replace
 * the recorded value. Rejecting every fix outside the tracking interval would break these behaviors.
 * <p>
 * To preserve those rules without repeating the full device mapping lookup for each arrival,
 * {@link #canReject(TimePoint, MarkCandidatesForDevice, Batch)} first checks whether the timestamp is
 * outside the race's tracking interval. It then uses
 * {@link MarkCandidatesForDevice#getMarks()} to obtain all marks to which the device could be mapped, irrespective of
 * the device mappings' time ranges. The listener owns one resolver per invocation, avoiding repeated device hash
 * queries while still observing newly published device mapping snapshots during that invocation. If there are no such
 * marks, the out-of-range fix can be rejected immediately. Otherwise, rejection requires both of the following
 * conditions for <em>every</em> potentially
 * affected mark:
 * <ul>
 * <li>The mark's track already contains a usable fix within the race's tracking interval, so it does not depend on the
 * out-of-range fallback. Usability is determined by {@link GPSFixTrack#getFirstFixAtOrAfter(TimePoint)}, which takes
 * fix validity into account; the mere presence of a raw fix in that interval is not sufficient.</li>
 * <li>The incoming timestamp lies strictly before the first or strictly after the last raw fix already in that track.
 * These bounds may extend beyond the race's tracking interval because earlier fixes have been retained. Keeping all
 * timestamps within these bounds on the ordinary processing path preserves the possibility of replacing a previously
 * accepted fix, including one outside the race's tracking interval.</li>
 * </ul>
 * A missing or empty mark track, or one with only out-of-range fixes, therefore still needs the ordinary device mapping
 * lookup and the fallback selection in {@link FixLoaderAndTracker}. The same applies when the start of tracking is
 * unknown. An unknown end of tracking leaves the interval open towards the future. A {@code false} result from this
 * filter means that ordinary processing is required, not that the fix must be inserted. The listener also bypasses the
 * filter when live-delay reporting is requested, because that reporting needs the device mappings even for fixes that
 * will not be inserted.
 * <p>
 * The information needed from each mark track is cached in a {@link MarkTrackSummary}. Reusing an up-to-date summary
 * avoids acquiring the track's read lock for every irrelevant fix. The summary is checked against the race's track
 * object, its {@link GPSFixTrack#getFixesAndValidityVersion() fixes-and-validity revision}, its
 * {@link GPSFixTrack#getMillisecondsOverWhichToAverageSpeed() speed-averaging interval}, and the race's tracking
 * bounds. This also detects changes made by writers other than the owning {@link FixLoaderAndTracker}; the cache does
 * not rely on that loader having observed every addition or replacement.
 */
class OutOfRangeFixFilter {
    private final DynamicTrackedRace race;
    private final Map<Mark, MarkTrackSummary> summaries = new ConcurrentHashMap<>();

    OutOfRangeFixFilter(final DynamicTrackedRace race) {
        this.race = race;
    }

    /**
     * Determines whether the receiving race can skip ordinary processing of a fix from the resolver's device at
     * {@code timePoint}, while preserving the mark-position fallback and replacement rules described above. Neither the
     * fix nor any track is modified by this check.
     * <p>
     * For each invocation of the fix listener, obtain the resolver by calling
     * {@link RegattaLogDeviceMappings#createMarkCandidatesForDevice(DeviceIdentifier)} on the receiving
     * {@link FixLoaderAndTracker}'s {@code deviceMappings}, using the device supplied to that invocation. Reuse this
     * resolver for all fixes in that invocation, but never share it with overlapping or reentrant invocations.
     *
     * @param timePoint
     *            the fix's timestamp, not the time at which it arrived
     * @param markCandidates
     *            the invocation-owned resolver for this device and the receiving race's device mappings; its cached
     *            candidate set is refreshed when a new device mapping snapshot is observed
     * @param metrics
     *            the invocation's counters, or {@code null} when diagnostics are disabled
     * @return {@code true} if the fix can be discarded for this race; {@code false} if the caller must perform the
     *         ordinary time-dependent device mapping lookup and apply the track-specific acceptance rules
     */
    boolean canReject(final TimePoint timePoint, final RegattaLogDeviceMappings<?>.MarkCandidatesForDevice markCandidates,
            final Batch metrics) {
        final TimePoint startOfTracking = race.getStartOfTracking();
        final TimePoint endOfTracking = race.getEndOfTracking();
        // Chronological archive imports usually deliver newer fixes to already-loaded historical races.
        // That's why first checking for timePoint.after(endOfTracking) is more likely to shortcut evaluation:
        boolean result = startOfTracking != null && (endOfTracking != null && timePoint.after(endOfTracking)
                || timePoint.before(startOfTracking));
        if (result) {
            final Set<Mark> marks = markCandidates.getMarks();
            for (final Mark mark : marks) {
                // Missing tracks are not cached: creation by any connector becomes visible on the next lookup.
                final GPSFixTrack<Mark, GPSFix> track = race.getTrack(mark);
                if (track == null) {
                    result = false;
                    if (metrics != null) {
                        metrics.increment(Counter.MISSING_MARK_TRACKS);
                    }
                } else {
                    MarkTrackSummary summary = summaries.get(mark);
                    if (summary == null || !summary.isUpToDate(track, startOfTracking, endOfTracking)) {
                        if (metrics != null) {
                            metrics.increment(summary == null ? Counter.SUMMARY_COLD_MISSES : Counter.SUMMARY_STALE_MISSES);
                        }
                        summary = new MarkTrackSummary(track, startOfTracking, endOfTracking);
                        summaries.put(mark, summary);
                    } else if (metrics != null) {
                        metrics.increment(Counter.SUMMARY_HITS);
                    }
                    // A concurrent write or validity-cache resumption conservatively takes the ordinary path.
                    final boolean isUpToDate = summary.isUpToDate(track, startOfTracking, endOfTracking);
                    result = isUpToDate && summary.canReject(timePoint);
                    if (metrics != null && !result) {
                        metrics.increment(!isUpToDate ? Counter.SUMMARY_CHANGED_DURING_CHECK
                                : !summary.hasInRangeFix ? Counter.NO_USABLE_IN_RANGE_FIX : Counter.WITHIN_RETAINED_BOUNDS);
                    }
                }
                if (!result) {
                    break;
                }
            }
            if (metrics != null) {
                metrics.increment(result ? marks.isEmpty() ? Counter.REJECTED_NO_MARK_MAPPING : Counter.REJECTED_MARK_SUMMARY
                        : Counter.MARK_FALLBACKS);
            }
        } else if (metrics != null) {
            metrics.increment(Counter.IN_RANGE_OR_UNKNOWN_START);
        }
        return result;
    }

    /**
     * Captures whether a mark track has usable data within the race's tracking interval and how far its retained raw
     * fixes extend. Both are needed: the first determines whether the out-of-range fallback is still necessary, while
     * the second keeps potential replacements of already accepted fixes on the ordinary processing path.
     * <p>
     * The constructor reads these values together under {@link GPSFixTrack#lockForRead() the track's read lock}.
     * {@link #isUpToDate(GPSFixTrack, TimePoint, TimePoint)} checks whether they can still be reused. A changed track
     * object, revision, speed-averaging interval or tracking boundary causes the caller to rebuild the summary; if a
     * further change is detected after construction, the caller conservatively leaves the fix to ordinary processing.
     */
    private static final class MarkTrackSummary {
        private final GPSFixTrack<Mark, GPSFix> track;
        private final long version;
        private final long speedAveragingMillis;
        private final TimePoint start;
        private final TimePoint end;
        private final boolean hasInRangeFix;
        private final TimePoint firstRawFix;
        private final TimePoint lastRawFix;

        /**
         * Takes a snapshot of the mark-track information needed to decide whether an out-of-range fix can be rejected.
         * The track's {@link GPSFixTrack#lockForRead() read lock} is held while recording its revision, speed-averaging
         * interval, usable in-range data and raw-fix bounds, so these values describe the same track state.
         * <p>
         * {@link GPSFixTrack#getFirstFixAtOrAfter(TimePoint)} determines whether the mark has usable data within the
         * supplied tracking interval. The raw-fix bounds are recorded separately because even fixes outside that
         * interval, or fixes excluded by validity checks, may already have been accepted and must remain eligible for
         * ordinary replacement processing. Before using this snapshot, the caller checks
         * {@link #isUpToDate(GPSFixTrack, TimePoint, TimePoint)} to detect changes since it was taken.
         *
         * @param track
         *            the mark's track in the receiving race
         * @param startOfTracking
         *            the inclusive start of the race's tracking interval; must not be {@code null}
         * @param endOfTracking
         *            the inclusive end of the race's tracking interval, or {@code null} if tracking is open-ended
         */
        private MarkTrackSummary(final GPSFixTrack<Mark, GPSFix> track, final TimePoint startOfTracking,
                final TimePoint endOfTracking) {
            this.track = track;
            this.start = startOfTracking;
            this.end = endOfTracking;
            track.lockForRead();
            try {
                version = track.getFixesAndValidityVersion();
                speedAveragingMillis = track.getMillisecondsOverWhichToAverageSpeed();
                final GPSFix firstAtOrAfterStartOfTracking = track.getFirstFixAtOrAfter(startOfTracking);
                hasInRangeFix = firstAtOrAfterStartOfTracking != null && (endOfTracking == null
                        || !firstAtOrAfterStartOfTracking.getTimePoint().after(endOfTracking));
                final GPSFix first = track.getFirstRawFix();
                final GPSFix last = track.getLastRawFix();
                firstRawFix = first == null ? null : first.getTimePoint();
                lastRawFix = last == null ? null : last.getTimePoint();
            } finally {
                track.unlockAfterRead();
            }
        }

        /**
         * Checks whether this snapshot still describes the supplied track and tracking interval, without acquiring the
         * track's read lock. This lets repeated checks of irrelevant fixes reuse the cached data instead of repeating
         * the track queries performed by the constructor.
         * <p>
         * Track identity is compared first: replacing a track invalidates the snapshot even if the replacement has the
         * same revision number. The {@link GPSFixTrack#getFixesAndValidityVersion() fixes-and-validity revision}
         * detects accepted additions, replacements and validity-cache resets, including changes made outside the owning
         * {@link FixLoaderAndTracker}. The speed-averaging interval is also compared because it affects fix validity.
         * Finally, the supplied tracking bounds must match those used to determine {@link #hasInRangeFix}.
         * <p>
         * The caller uses a failed check to rebuild the snapshot. It checks again before using
         * {@link #canReject(TimePoint)}, falling back to ordinary processing if another change is detected. A
         * successful check does not prevent subsequent writes; this method checks freshness rather than locking the
         * track for use.
         *
         * @param trackToCheck
         *            the track obtained from the receiving race for this mark
         * @param startOfTracking
         *            the race's start of tracking as observed by the caller
         * @param endOfTracking
         *            the race's end of tracking as observed by the caller, or {@code null} if tracking is open-ended
         * @return {@code true} if the track identity and all compared inputs still match this snapshot; {@code false}
         *         if the cached information must not be used to reject the fix
         */
        private boolean isUpToDate(final GPSFixTrack<Mark, GPSFix> trackToCheck, final TimePoint startOfTracking,
                final TimePoint endOfTracking) {
            return track == trackToCheck && version == track.getFixesAndValidityVersion()
                    && speedAveragingMillis == track.getMillisecondsOverWhichToAverageSpeed()
                    && Objects.equals(start, startOfTracking) && Objects.equals(end, endOfTracking);
        }

        /**
         * Applies this mark's rejection conditions to a fix whose timestamp the enclosing filter has already been found
         * to be outside the race's tracking interval. The caller must also have checked
         * {@link #isUpToDate(GPSFixTrack, TimePoint, TimePoint)} before relying on this snapshot.
         * <p>
         * A usable in-range fix means the mark does not need another out-of-range fix as a fallback position. The
         * incoming timestamp must additionally lie strictly outside the retained raw-fix bounds. Timestamps at those
         * bounds or between them are left to ordinary processing, where an already accepted fix may be replaced.
         * Keeping that entire interval avoids caching every individual timestamp and conservatively allows the ordinary
         * acceptance rules to decide about gaps between retained fixes as well.
         * <p>
         * This decision concerns only this mark. The enclosing filter may reject the fix for the race only if every
         * mark potentially associated with its device allows rejection.
         *
         * @param timePoint
         *            the incoming fix's timestamp, already known to be outside the race's tracking interval
         * @return {@code true} if this mark needs neither a fallback nor replacement processing for the fix;
         *         {@code false} if the fix must remain on the ordinary processing path
         */
        private boolean canReject(final TimePoint timePoint) {
            return hasInRangeFix && firstRawFix != null && lastRawFix != null
                    && (timePoint.before(firstRawFix) || timePoint.after(lastRawFix));
        }
    }
}
