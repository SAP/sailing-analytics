package com.sap.sailing.domain.racelogtracking.impl.fixtracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sap.sailing.domain.abstractlog.AbstractLogEventAuthor;
import com.sap.sailing.domain.abstractlog.impl.LogEventAuthorImpl;
import com.sap.sailing.domain.abstractlog.regatta.RegattaLog;
import com.sap.sailing.domain.abstractlog.regatta.events.RegattaLogDeviceMappingEvent;
import com.sap.sailing.domain.abstractlog.regatta.events.RegattaLogDeviceMarkMappingEvent;
import com.sap.sailing.domain.abstractlog.regatta.events.impl.RegattaLogDeviceMarkMappingEventImpl;
import com.sap.sailing.domain.abstractlog.regatta.events.impl.RegattaLogRevokeEventImpl;
import com.sap.sailing.domain.abstractlog.regatta.impl.RegattaLogImpl;
import com.sap.sailing.domain.base.Mark;
import com.sap.sailing.domain.base.impl.MarkImpl;
import com.sap.sailing.domain.common.DeviceIdentifier;
import com.sap.sailing.domain.common.tracking.GPSFix;
import com.sap.sailing.domain.common.tracking.impl.GPSFixImpl;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics.Batch;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics.Counter;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics.Snapshot;
import com.sap.sailing.domain.racelogtracking.impl.SmartphoneImeiIdentifierImpl;
import com.sap.sailing.domain.tracking.DynamicTrackedRace;
import com.sap.sailing.domain.tracking.impl.DynamicGPSFixTrackImpl;
import com.sap.sse.common.MultiTimeRange;
import com.sap.sse.common.TimePoint;
import com.sap.sse.common.impl.DegreePosition;

/**
 * Exercises {@link OutOfRangeFixFilter} with real candidate resolvers and explicitly populated mark tracks. Device
 * mappings are published through a {@link RegattaLog}, so the package-private resolver need not be mocked across the
 * separate class loaders used by Mockito in the OSGi test runtime. Mapping callbacks do not load fixes here; each
 * test supplies its track contents directly.
 */
public class OutOfRangeFixFilterTest {
    private final DynamicTrackedRace race = mock(DynamicTrackedRace.class);
    private final DeviceIdentifier device = new SmartphoneImeiIdentifierImpl("Historical device");
    private final Mark mark = new MarkImpl("Mark");
    private final AbstractLogEventAuthor author = new LogEventAuthorImpl("Test", /* priority */ 0);
    private final RegattaLog log = new RegattaLogImpl("Regatta log");
    private final RegattaLogDeviceMappings<Mark> mappings =
            new RegattaLogDeviceMappings<Mark>(Collections.singleton(log), "Historical race") {
                @Override
                protected void deviceIdAdded(final DeviceIdentifier deviceIdentifier) {
                }

                @Override
                protected void deviceIdRemoved(final DeviceIdentifier deviceIdentifier) {
                }

                @Override
                protected void newTimeRangesCovered(final Mark item,
                        final Map<RegattaLogDeviceMappingEvent<Mark>, MultiTimeRange> newlyCoveredTimeRanges) {
                }
            };
    private final RegattaLogDeviceMappings<?>.MarkCandidatesForDevice markCandidates =
            mappings.createMarkCandidatesForDevice(device);
    private final RegattaLogDeviceMarkMappingEvent markMapping = createMarkMapping(mark);
    private final DynamicGPSFixTrackImpl<Mark> track = spy(new DynamicGPSFixTrackImpl<>(mark,
            /* millisecondsOverWhichToAverage */ 10000));
    private final OutOfRangeFixFilter filter = new OutOfRangeFixFilter(race);

    @BeforeEach
    public void setUp() {
        when(race.getStartOfTracking()).thenReturn(time(/* millis */ 100000));
        when(race.getEndOfTracking()).thenReturn(time(/* millis */ 200000));
        when(race.getTrack(mark)).thenReturn(track);
        log.add(markMapping);
    }

    @AfterEach
    public void tearDown() {
        mappings.stop();
    }

    @Test
    public void boatOnlyDevicesRejectBeforeAndAfterRace() {
        log.add(new RegattaLogRevokeEventImpl(author, markMapping, "No candidate mark"));
        assertTrue(rejects(/* millis */ 99999));
        assertTrue(rejects(/* millis */ 200001));
        verify(race, never()).getTrack(mark);
    }

    @Test
    public void trackingBoundsAreInclusiveAndOpenEndedRacesStayOpen() {
        assertFalse(rejectsWithoutResolvingMarks(/* millis */ 100000));
        assertFalse(rejectsWithoutResolvingMarks(/* millis */ 200000));
        when(race.getEndOfTracking()).thenReturn(/* value */ null);
        assertFalse(rejectsWithoutResolvingMarks(/* millis */ 900000));
    }

    @Test
    public void absentStartIsConservative() {
        when(race.getStartOfTracking()).thenReturn(/* value */ null);
        assertFalse(rejectsWithoutResolvingMarks(/* millis */ 900000));
    }

    @Test
    public void prepopulatedTrackRejectsWithoutLockingOnCacheHits() {
        final Logger metricsLogger = Logger.getLogger(FixIngestionMetrics.class.getName());
        final Level previousLevel = metricsLogger.getLevel();
        metricsLogger.setLevel(Level.FINER);
        try {
            final Snapshot before = FixIngestionMetrics.snapshot();
            final Batch metrics = FixIngestionMetrics.startBatch();
            track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
            assertTrue(filter.canReject(time(/* millis */ 900000), markCandidates, metrics));
            clearInvocations((Object) track);
            for (int i = 0; i < 5000; i++) {
                assertTrue(filter.canReject(time(900001 + i), markCandidates, metrics));
            }
            metrics.finish("Historical race", device, /* completed */ true);
            verify(track, never()).lockForRead();
            final Snapshot counts = FixIngestionMetrics.snapshot().since(before);
            assertEquals(/* expected */ 5000, counts.get(Counter.SUMMARY_HITS));
            assertEquals(/* expected */ 1, counts.get(Counter.SUMMARY_COLD_MISSES));
            assertEquals(/* expected */ 5001, counts.get(Counter.REJECTED_MARK_SUMMARY));
        } finally {
            metricsLogger.setLevel(previousLevel);
        }
    }

    @Test
    public void extendedRawBoundsPreservePreviouslyAcceptedReplacements() {
        track.addGPSFix(fix(/* millis */ 50000, /* latitude */ 54));
        track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        track.addGPSFix(fix(/* millis */ 250000, /* latitude */ 54));
        assertFalse(rejects(/* millis */ 50000));
        assertFalse(rejects(/* millis */ 250000));
        assertFalse(rejects(/* millis */ 75000));
        assertTrue(rejects(/* millis */ 49999));
        assertTrue(rejects(/* millis */ 250001));
    }

    @Test
    public void pingOnlyAndEmptyTracksUseOrdinaryBoundarySelection() {
        assertFalse(rejects(/* millis */ 50000));
        track.addGPSFix(fix(/* millis */ 40000, /* latitude */ 54));
        assertFalse(rejects(/* millis */ 50000));
        assertFalse(rejects(/* millis */ 250000));
    }

    @Test
    public void newTracksCreatedByOtherWritersBecomeVisible() {
        when(race.getTrack(mark)).thenReturn(/* value */ null);
        assertFalse(rejects(/* millis */ 900000));
        track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        when(race.getTrack(mark)).thenReturn(track);
        assertTrue(rejects(/* millis */ 900000));
    }

    @Test
    public void directWritesExtendCachedBoundsWithoutLoaderNotifications() {
        track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        assertTrue(rejects(/* millis */ 900000));
        track.addGPSFix(fix(/* millis */ 900000, /* latitude */ 54));
        assertFalse(rejects(/* millis */ 900000));
        assertTrue(rejects(/* millis */ 900001));
    }

    @Test
    public void inRangeOutliersDoNotCountAsUsableData() {
        track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        track.addGPSFix(fix(/* millis */ 150001, /* latitude */ -54));
        assertNull(track.getFirstFixAtOrAfter(time(/* millis */ 100000)));
        assertFalse(rejects(/* millis */ 900000));
    }

    @Test
    public void replacementsInvalidateCachedUsableData() {
        track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        track.addGPSFix(fix(/* millis */ 150001, /* latitude */ 54));
        assertTrue(rejects(/* millis */ 900000));
        track.addGPSFix(fix(/* millis */ 150001, /* latitude */ -54));
        assertFalse(rejects(/* millis */ 900000));
    }

    @Test
    public void validityResumptionInvalidatesSummaryBuiltWhileLoading() {
        track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        assertTrue(rejects(/* millis */ 900000));
        track.suspendValidityAndMaxSpeedCaching();
        track.addGPSFix(fix(/* millis */ 150001, /* latitude */ -54));
        // The existing fix still has its pre-loading validity cached until resumption.
        assertTrue(rejects(/* millis */ 900000));
        track.resumeValidityAndMaxSpeedCaching();
        assertFalse(rejects(/* millis */ 900000));
    }

    @Test
    public void trackingBoundChangesRecheckUsableData() {
        track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        assertTrue(rejects(/* millis */ 900000));
        when(race.getStartOfTracking()).thenReturn(time(/* millis */ 160000));
        assertFalse(rejects(/* millis */ 900000));
        when(race.getStartOfTracking()).thenReturn(time(/* millis */ 100000));
        assertTrue(rejects(/* millis */ 900000));
        when(race.getEndOfTracking()).thenReturn(time(/* millis */ 140000));
        assertFalse(rejects(/* millis */ 900000));
    }

    @Test
    public void everyPotentialMarkMustHaveUsableData() {
        track.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        assertTrue(rejects(/* millis */ 900000));
        final Mark otherMark = new MarkImpl("Other mark");
        log.add(createMarkMapping(otherMark));
        assertFalse(rejects(/* millis */ 900000));
        final DynamicGPSFixTrackImpl<Mark> otherTrack = new DynamicGPSFixTrackImpl<>(otherMark,
                /* millisecondsOverWhichToAverage */ 10000);
        when(race.getTrack(otherMark)).thenReturn(otherTrack);
        otherTrack.addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        assertTrue(rejects(/* millis */ 900000));
    }

    private boolean rejects(final long millis) {
        return filter.canReject(time(millis), markCandidates, /* metrics */ null);
    }

    private boolean rejectsWithoutResolvingMarks(final long millis) {
        // A null resolver makes any accidental candidate access fail without mocking the package-private type.
        return filter.canReject(time(millis), /* markCandidates */ null, /* metrics */ null);
    }

    private RegattaLogDeviceMarkMappingEvent createMarkMapping(final Mark target) {
        return new RegattaLogDeviceMarkMappingEventImpl(TimePoint.now(), author, target, device,
                TimePoint.BeginningOfTime, TimePoint.EndOfTime);
    }

    private GPSFix fix(final long millis, final double latitude) {
        return new GPSFixImpl(new DegreePosition(latitude, /* lngDeg */ 10), time(millis));
    }

    private TimePoint time(final long millis) {
        return TimePoint.of(millis);
    }
}
