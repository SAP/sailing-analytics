package com.sap.sailing.domain.racelogtracking.impl.fixtracker;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import com.sap.sailing.domain.base.Mark;
import com.sap.sailing.domain.common.DeviceIdentifier;
import com.sap.sailing.domain.common.tracking.GPSFix;
import com.sap.sailing.domain.racelog.tracking.FixReceivedListener;
import com.sap.sailing.domain.racelog.tracking.SensorFixStore;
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
 * care: a {@link Mark} may have a continuously reporting tracker, but its position can also be recorded by a single
 * GPS fix when someone "pings" it. A mark pinged before the first race of a day is not necessarily pinged again for
 * each subsequent race unless it has moved. The recorded position is assumed to remain applicable until a new ping
 * supplies a replacement. Consequently, the absence of a fix within a race's tracking interval does not mean that
 * the mark's position is unknown; a fix outside that interval may be the only available evidence of its position.
 * <p>
 * {@link FixLoaderAndTracker} implements this fallback by accepting fixes outside the tracking interval when a mark
 * has no usable fix inside it. An empty track can receive its first fix, and later arrivals can improve the fallback
 * by being closer to the start of tracking from before it, or closer to the end of tracking from after it. For example,
 * a morning ping may supply a mark's position for an afternoon race, while a subsequently received ping just before
 * that race can provide a better fallback. Fixes already loaded are retained, and a fix at an existing timestamp may
 * replace the recorded value. Rejecting every fix outside the tracking interval would break these behaviors.
 * <p>
 * To preserve those rules without repeating the full device mapping lookup for each arrival,
 * {@link #canReject(DeviceIdentifier, TimePoint, RegattaLogDeviceMappings)} first checks whether the timestamp is
 * outside the race's tracking interval. It then uses {@link RegattaLogDeviceMappings#getMarksForDevice(DeviceIdentifier)}
 * to obtain all marks to which the device could be mapped, irrespective of the device mappings' time ranges. If there
 * are no such marks, the out-of-range fix can be rejected immediately. Otherwise, rejection requires both of the
 * following conditions for <em>every</em> potentially affected mark:
 * <ul>
 * <li>The mark's track already contains a usable fix within the race's tracking interval, so it does not depend on
 * the out-of-range fallback. Usability is determined by {@link GPSFixTrack#getFirstFixAtOrAfter(TimePoint)}, which
 * takes fix validity into account; the mere presence of a raw fix in that interval is not sufficient.</li>
 * <li>The incoming timestamp lies strictly before the first or strictly after the last raw fix already in that track.
 * These bounds may extend beyond the race's tracking interval because earlier fixes have been retained. Keeping all
 * timestamps within these bounds on the ordinary processing path preserves the possibility of replacing a previously
 * accepted fix, including one outside the current tracking interval.</li>
 * </ul>
 * A missing or empty mark track, or one with only out-of-range fixes, therefore still needs the ordinary device mapping
 * lookup and the fallback selection in {@link FixLoaderAndTracker}. The same applies when the start of tracking is
 * unknown. An unknown end of tracking leaves the interval open towards the future. A {@code false} result from this
 * filter means that ordinary processing is required, not that the fix must be inserted. The listener also bypasses
 * the filter when live-delay reporting is requested, because that reporting needs the device mappings even for fixes
 * that will not be inserted.
 * <p>
 * The information needed from each mark track is cached in a {@link MarkTrackSummary}. Reusing a current summary avoids
 * acquiring the track's read lock for every irrelevant fix. The summary is checked against the current track object,
 * its {@link GPSFixTrack#getFixesAndValidityVersion() fixes-and-validity revision}, its
 * {@link GPSFixTrack#getMillisecondsOverWhichToAverageSpeed() speed-averaging interval}, and the race's tracking bounds.
 * This also detects changes made by writers other than the owning {@link FixLoaderAndTracker}; the cache does not rely
 * on that loader having observed every addition or replacement.
 */
class OutOfRangeFixFilter {
    private final DynamicTrackedRace race;
    private final Map<Mark, MarkTrackSummary> summaries = new ConcurrentHashMap<>();

    OutOfRangeFixFilter(final DynamicTrackedRace race) {
        this.race = race;
    }

    /**
     * Determines whether the receiving race can skip ordinary processing of a fix from {@code device} at
     * {@code timePoint}, while preserving the mark-position fallback and replacement rules described above.
     * Neither the fix nor any track is modified by this check.
     *
     * @param device
     *            the device that supplied the fix
     * @param timePoint
     *            the fix's timestamp, not the time at which it arrived
     * @param mappings
     *            the receiving race's device mappings, used to identify every potentially affected mark
     * @return {@code true} if the fix can be discarded for this race; {@code false} if the caller must perform the
     *         ordinary time-dependent device mapping lookup and apply the track-specific acceptance rules
     */
    boolean canReject(final DeviceIdentifier device, final TimePoint timePoint,
            final RegattaLogDeviceMappings<?> mappings) {
        final TimePoint start = race.getStartOfTracking();
        final TimePoint end = race.getEndOfTracking();
        boolean result = start != null && (timePoint.before(start) || end != null && timePoint.after(end));
        if (result) {
            for (final Mark mark : mappings.getMarksForDevice(device)) {
                // Missing tracks are not cached: creation by any connector becomes visible on the next lookup.
                final GPSFixTrack<Mark, GPSFix> track = race.getTrack(mark);
                if (track == null) {
                    result = false;
                } else {
                    MarkTrackSummary summary = summaries.get(mark);
                    if (summary == null || !summary.isCurrent(track, start, end)) {
                        summary = new MarkTrackSummary(track, start, end);
                        summaries.put(mark, summary);
                    }
                    // A concurrent write or validity-cache resumption conservatively takes the ordinary path.
                    result = summary.isCurrent(track, start, end) && summary.canReject(timePoint);
                }
                if (!result) {
                    break;
                }
            }
        }
        return result;
    }

    /**
     * Captures whether a mark track has usable data within the race's tracking interval and how far its retained raw
     * fixes extend. Both are needed: the first determines whether the out-of-range fallback is still necessary, while
     * the second keeps potential replacements of already accepted fixes on the ordinary processing path.
     * <p>
     * The constructor reads these values together under {@link GPSFixTrack#lockForRead() the track's read lock}.
     * {@link #isCurrent(GPSFixTrack, TimePoint, TimePoint)} checks whether they can still be reused. A changed track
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

        private MarkTrackSummary(final GPSFixTrack<Mark, GPSFix> track, final TimePoint start, final TimePoint end) {
            this.track = track;
            this.start = start;
            this.end = end;
            track.lockForRead();
            try {
                version = track.getFixesAndValidityVersion();
                speedAveragingMillis = track.getMillisecondsOverWhichToAverageSpeed();
                final GPSFix firstInRange = track.getFirstFixAtOrAfter(start);
                hasInRangeFix = firstInRange != null && (end == null || !firstInRange.getTimePoint().after(end));
                final GPSFix first = track.getFirstRawFixAtOrAfter(TimePoint.BeginningOfTime);
                final GPSFix last = track.getLastRawFix();
                firstRawFix = first == null ? null : first.getTimePoint();
                lastRawFix = last == null ? null : last.getTimePoint();
            } finally {
                track.unlockAfterRead();
            }
        }

        private boolean isCurrent(final GPSFixTrack<Mark, GPSFix> currentTrack, final TimePoint currentStart,
                final TimePoint currentEnd) {
            return track == currentTrack && version == track.getFixesAndValidityVersion()
                    && speedAveragingMillis == track.getMillisecondsOverWhichToAverageSpeed()
                    && Objects.equals(start, currentStart) && Objects.equals(end, currentEnd);
        }

        private boolean canReject(final TimePoint timePoint) {
            return hasInRangeFix && firstRawFix != null && lastRawFix != null
                    && (timePoint.before(firstRawFix) || timePoint.after(lastRawFix));
        }
    }
}
