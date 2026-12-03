package com.sap.sailing.domain.racelogtracking.impl.fixtracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sap.sailing.domain.abstractlog.AbstractLogEventAuthor;
import com.sap.sailing.domain.abstractlog.impl.LogEventAuthorImpl;
import com.sap.sailing.domain.abstractlog.regatta.RegattaLog;
import com.sap.sailing.domain.abstractlog.regatta.events.RegattaLogDeviceMarkMappingEvent;
import com.sap.sailing.domain.abstractlog.regatta.events.impl.RegattaLogDefineMarkEventImpl;
import com.sap.sailing.domain.abstractlog.regatta.events.impl.RegattaLogDeviceBoatMappingEventImpl;
import com.sap.sailing.domain.abstractlog.regatta.events.impl.RegattaLogDeviceMarkMappingEventImpl;
import com.sap.sailing.domain.abstractlog.regatta.events.impl.RegattaLogRevokeEventImpl;
import com.sap.sailing.domain.abstractlog.regatta.impl.RegattaLogImpl;
import com.sap.sailing.domain.base.Boat;
import com.sap.sailing.domain.base.BoatClass;
import com.sap.sailing.domain.base.Mark;
import com.sap.sailing.domain.base.RaceDefinition;
import com.sap.sailing.domain.base.impl.BoatClassImpl;
import com.sap.sailing.domain.base.impl.CourseImpl;
import com.sap.sailing.domain.base.impl.MarkImpl;
import com.sap.sailing.domain.base.impl.RaceDefinitionImpl;
import com.sap.sailing.domain.base.impl.RegattaImpl;
import com.sap.sailing.domain.base.impl.WaypointImpl;
import com.sap.sailing.domain.common.CompetitorRegistrationType;
import com.sap.sailing.domain.common.DeviceIdentifier;
import com.sap.sailing.domain.common.tracking.GPSFix;
import com.sap.sailing.domain.common.tracking.impl.GPSFixImpl;
import com.sap.sailing.domain.racelog.RaceLogAndTrackedRaceResolver;
import com.sap.sailing.domain.racelog.impl.EmptyRaceLogStore;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics.Counter;
import com.sap.sailing.domain.racelog.tracking.FixIngestionMetrics.Snapshot;
import com.sap.sailing.domain.racelog.tracking.FixReceivedListener;
import com.sap.sailing.domain.racelog.tracking.SensorFixStore;
import com.sap.sailing.domain.racelogsensortracking.SensorFixMapperFactory;
import com.sap.sailing.domain.racelogtracking.impl.SmartphoneImeiIdentifierImpl;
import com.sap.sailing.domain.ranking.OneDesignRankingMetric;
import com.sap.sailing.domain.regattalog.impl.EmptyRegattaLogStore;
import com.sap.sailing.domain.tracking.impl.DynamicTrackedRaceImpl;
import com.sap.sailing.domain.tracking.impl.DynamicTrackedRegattaImpl;
import com.sap.sailing.domain.tracking.impl.EmptyWindStore;
import com.sap.sse.common.TimePoint;
import com.sap.sse.common.Timed;
import com.sap.sse.common.Util;
import com.sap.sse.common.impl.DegreePosition;
import com.sap.sse.concurrent.NamedReentrantReadWriteLock;

/** Exercises the actual store listener and RegattaLog mapping lifecycle without a database. */
@Timeout(30)
public class FixLoaderOutOfRangeTest {
    private final DeviceIdentifier device = new SmartphoneImeiIdentifierImpl("Reused device");
    private final Mark mark = new MarkImpl("Mark");
    private final Mark secondMark = new MarkImpl("Second mark");
    private final AbstractLogEventAuthor author = new LogEventAuthorImpl("Test", /* priority */ 0);
    private final RegattaLog log = new RegattaLogImpl("Regatta log");
    private final SensorFixStore store = mock(SensorFixStore.class);
    private final Map<DeviceIdentifier, FixReceivedListener<Timed>> listeners = new ConcurrentHashMap<>();
    private DynamicTrackedRaceImpl race;
    private FixLoaderAndTracker loader;
    private final Logger metricsLogger = Logger.getLogger(FixIngestionMetrics.class.getName());
    private Level previousMetricsLevel;

    @BeforeEach
    public void setUp() throws Exception {
        previousMetricsLevel = metricsLogger.getLevel();
        metricsLogger.setLevel(Level.FINE);
        doAnswer(invocation -> {
            listeners.put(invocation.getArgument(/* index */ 1), invocation.getArgument(/* index */ 0));
            return null;
        }).when(store).addListener(any(), any(DeviceIdentifier.class));
        final BoatClass boatClass = new BoatClassImpl("505", /* typicallyStartsUpwind */ true);
        final RegattaImpl regatta = new RegattaImpl(EmptyRaceLogStore.INSTANCE, EmptyRegattaLogStore.INSTANCE,
                "Historical regatta", boatClass, /* canBoatsOfCompetitorsChangePerRace */ true,
                CompetitorRegistrationType.CLOSED, /* startDate */ null, /* endDate */ null,
                /* trackedRegattaRegistry */ null, /* scoringScheme */ null, "ID", /* courseArea */ null,
                UUID.randomUUID().toString());
        final RaceDefinition definition = new RaceDefinitionImpl("Race", new CourseImpl("Course",
                Arrays.asList(new WaypointImpl(mark), new WaypointImpl(secondMark))), boatClass, Collections.emptyMap());
        regatta.addRace(definition);
        race = new DynamicTrackedRaceImpl(new DynamicTrackedRegattaImpl(regatta), definition, Collections.emptyList(),
                EmptyWindStore.INSTANCE, /* delayToLiveInMillis */ 0, /* millisecondsOverWhichToAverageWind */ 0,
                /* millisecondsOverWhichToAverageSpeed */ 0, /* useMarkPassingCalculator */ false,
                OneDesignRankingMetric::new, mock(RaceLogAndTrackedRaceResolver.class), /* trackingConnectorInfo */ null,
                /* markPassingRaceFingerprintRegistry */ null, /* maneuverRaceFingerprintRegistry */ null);
        race.setStartOfTrackingReceived(time(/* millis */ 100000));
        race.setEndOfTrackingReceived(time(/* millis */ 200000));
        loader = new FixLoaderAndTracker(race, store, mock(SensorFixMapperFactory.class),
                /* removeOutliersFromCompetitorTracks */ false);
        log.add(new RegattaLogDefineMarkEventImpl(time(/* millis */ 1), author, time(/* millis */ 1), /* passId */ 0, mark));
        log.add(new RegattaLogDefineMarkEventImpl(time(/* millis */ 2), author, time(/* millis */ 2), /* passId */ 0, secondMark));
        race.attachRegattaLog(log);
    }

    @AfterEach
    public void tearDown() throws InterruptedException {
        if (loader != null) {
            race.waitForLoadingToFinish();
            loader.stop(/* preemptive */ true, /* willBeRemoved */ false);
        }
        metricsLogger.setLevel(previousMetricsLevel);
    }

    @Test
    public void populatedHistoricalMarksSkipMappingLookupForWholeBatch() throws Exception {
        map(mark);
        race.getOrCreateTrack(mark).addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        final long lookups = deviceMappingLookupCount();
        final CountingDeviceIdentifier incomingDevice = new CountingDeviceIdentifier("Reused device", /* firstHashAction */ null);
        listeners.get(device).fixesReceived(incomingDevice,
                Collections.nCopies(/* n */ 5000, fix(/* millis */ 900000, /* latitude */ 54)),
                /* returnManeuverChanges */ false, /* returnLiveDelay */ false);
        assertEquals(/* expected */ 1, incomingDevice.hashCalls.get());
        assertEquals(lookups, deviceMappingLookupCount());
        assertNull(race.getTrack(mark).getFirstRawFixAtOrAfter(time(/* millis */ 900000)));
    }

    @Test
    public void boatOnlyBatchReusesEmptyCandidateSetInNonemptySnapshot() throws Exception {
        map(secondMark, new SmartphoneImeiIdentifierImpl("Other device"));
        log.add(new RegattaLogDeviceBoatMappingEventImpl(TimePoint.now(), author, mock(Boat.class), device,
                TimePoint.BeginningOfTime, TimePoint.EndOfTime));
        race.waitForLoadingToFinish();
        final CountingDeviceIdentifier incomingDevice = new CountingDeviceIdentifier("Reused device", /* firstHashAction */ null);
        final Snapshot before = FixIngestionMetrics.snapshot();
        listeners.get(device).fixesReceived(incomingDevice,
                Collections.nCopies(/* n */ 5000, fix(/* millis */ 900000, /* latitude */ 54)),
                /* returnManeuverChanges */ false, /* returnLiveDelay */ false);
        assertEquals(/* expected */ 1, incomingDevice.hashCalls.get());
        final Snapshot counts = FixIngestionMetrics.snapshot().since(before);
        assertEquals(/* expected */ 5000, counts.get(Counter.CONSIDERED_FIXES));
        assertEquals(/* expected */ 5000, counts.get(Counter.REJECTED_NO_MARK_MAPPING));
        assertEquals(/* expected */ 0, counts.get(Counter.DEVICE_MAPPING_LOOKUPS));
    }

    @Test
    public void lazyCandidateResolverRefreshesAfterSameDeviceAdditionsAndRevocations() throws Exception {
        map(secondMark, new SmartphoneImeiIdentifierImpl("Other device"));
        final CountingDeviceIdentifier incomingDevice = new CountingDeviceIdentifier("Reused device", /* firstHashAction */ null);
        final RegattaLogDeviceMappings<?>.MarkCandidatesForDevice candidates =
                mappings().createMarkCandidatesForDevice(incomingDevice);
        assertEquals(/* expected */ 0, incomingDevice.hashCalls.get());
        assertTrue(candidates.getMarks().isEmpty());
        assertTrue(candidates.getMarks().isEmpty());
        assertEquals(/* expected */ 1, incomingDevice.hashCalls.get());
        final RegattaLogDeviceMarkMappingEvent firstMapping = map(mark);
        assertEquals(Collections.singleton(mark), candidates.getMarks());
        assertEquals(/* expected */ 2, incomingDevice.hashCalls.get());
        final RegattaLogDeviceMarkMappingEvent secondMapping = map(secondMark);
        assertEquals(/* expected */ 2, candidates.getMarks().size());
        assertEquals(/* expected */ 3, incomingDevice.hashCalls.get());
        log.add(new RegattaLogRevokeEventImpl(author, firstMapping, "First mark removed"));
        assertEquals(Collections.singleton(secondMark), candidates.getMarks());
        assertEquals(/* expected */ 4, incomingDevice.hashCalls.get());
        log.add(new RegattaLogRevokeEventImpl(author, secondMapping, "Second mark removed"));
        assertTrue(candidates.getMarks().isEmpty());
        assertEquals(/* expected */ 5, incomingDevice.hashCalls.get());
    }

    @Test
    public void concurrentMarkAdditionIsObservedWithinOneListenerBatch() throws Exception {
        log.add(new RegattaLogDeviceBoatMappingEventImpl(TimePoint.now(), author, mock(Boat.class), device,
                TimePoint.BeginningOfTime, TimePoint.EndOfTime));
        race.waitForLoadingToFinish();
        final CountDownLatch firstFixProcessed = new CountDownLatch(/* count */ 1);
        final CountDownLatch mappingAdded = new CountDownLatch(/* count */ 1);
        final Timed secondFix = mock(GPSFix.class);
        when(secondFix.getTimePoint()).thenAnswer(invocation -> {
            firstFixProcessed.countDown();
            await(mappingAdded);
            return time(/* millis */ 900001);
        });
        when(((GPSFix) secondFix).getPosition()).thenReturn(new DegreePosition(/* latDeg */ 54, /* lngDeg */ 10));
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        final Snapshot before = FixIngestionMetrics.snapshot();
        try {
            final Future<?> delivery = executor.submit(() -> listeners.get(device).fixesReceived(device,
                    Arrays.asList(fix(/* millis */ 900000, /* latitude */ 54), secondFix),
                    /* returnManeuverChanges */ false, /* returnLiveDelay */ false));
            await(firstFixProcessed);
            map(mark);
            mappingAdded.countDown();
            delivery.get(/* timeout */ 5, TimeUnit.SECONDS);
            assertEquals(time(/* millis */ 900001), race.getTrack(mark).getLastRawFix().getTimePoint());
            final Snapshot counts = FixIngestionMetrics.snapshot().since(before);
            assertEquals(/* expected */ 2, counts.get(Counter.CONSIDERED_FIXES));
            assertEquals(/* expected */ 1, counts.get(Counter.REJECTED_NO_MARK_MAPPING));
            assertEquals(/* expected */ 1, counts.get(Counter.DEVICE_MAPPING_LOOKUPS));
            assertEquals(/* expected */ 1, counts.get(Counter.MARK_FALLBACKS));
        } finally {
            mappingAdded.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(/* timeout */ 5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void publicationDuringHashQueryIsObservedOnNextCandidateCheck() throws Exception {
        map(secondMark, new SmartphoneImeiIdentifierImpl("Other device"));
        final CountDownLatch hashQueryEntered = new CountDownLatch(/* count */ 1);
        final CountDownLatch mappingAdded = new CountDownLatch(/* count */ 1);
        final CountingDeviceIdentifier incomingDevice = new CountingDeviceIdentifier("Reused device", () -> {
            hashQueryEntered.countDown();
            await(mappingAdded);
        });
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            final Future<List<Set<Mark>>> observed = executor.submit(() -> {
                final RegattaLogDeviceMappings<?>.MarkCandidatesForDevice candidates =
                        mappings().createMarkCandidatesForDevice(incomingDevice);
                return Arrays.asList(candidates.getMarks(), candidates.getMarks());
            });
            await(hashQueryEntered);
            map(mark);
            mappingAdded.countDown();
            final List<Set<Mark>> sets = observed.get(/* timeout */ 5, TimeUnit.SECONDS);
            assertTrue(sets.get(/* index */ 0).isEmpty());
            assertEquals(Collections.singleton(mark), sets.get(/* index */ 1));
            assertEquals(/* expected */ 2, incomingDevice.hashCalls.get());
        } finally {
            mappingAdded.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(/* timeout */ 5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void reentrantBatchForAnotherDeviceKeepsOuterCandidatesIndependent() throws Exception {
        final DeviceIdentifier markDevice = new SmartphoneImeiIdentifierImpl("Other device");
        map(mark, markDevice);
        log.add(new RegattaLogDeviceBoatMappingEventImpl(TimePoint.now(), author, mock(Boat.class), device,
                TimePoint.BeginningOfTime, TimePoint.EndOfTime));
        race.waitForLoadingToFinish();
        final Timed secondFix = mock(Timed.class);
        when(secondFix.getTimePoint()).thenAnswer(invocation -> {
            listeners.get(markDevice).fixesReceived(markDevice,
                    Collections.singleton(fix(/* millis */ 900000, /* latitude */ 54)),
                    /* returnManeuverChanges */ false, /* returnLiveDelay */ false);
            return time(/* millis */ 900001);
        });
        final Snapshot before = FixIngestionMetrics.snapshot();
        listeners.get(device).fixesReceived(device, Arrays.asList(fix(/* millis */ 900000, /* latitude */ 54), secondFix),
                /* returnManeuverChanges */ false, /* returnLiveDelay */ false);
        final Snapshot counts = FixIngestionMetrics.snapshot().since(before);
        assertEquals(/* expected */ 2, counts.get(Counter.BATCHES));
        assertEquals(/* expected */ 3, counts.get(Counter.CONSIDERED_FIXES));
        assertEquals(/* expected */ 2, counts.get(Counter.REJECTED_NO_MARK_MAPPING));
        assertEquals(/* expected */ 1, counts.get(Counter.DEVICE_MAPPING_LOOKUPS));
        assertEquals(time(/* millis */ 900000), race.getTrack(mark).getLastRawFix().getTimePoint());
    }

    @Test
    public void boatOnlyDevicesSkipMappingsAndAddingMarkToSameDeviceTakesEffect() throws Exception {
        log.add(new RegattaLogDeviceBoatMappingEventImpl(TimePoint.now(), author, mock(Boat.class), device,
                TimePoint.BeginningOfTime, TimePoint.EndOfTime));
        race.waitForLoadingToFinish();
        final long lookups = deviceMappingLookupCount();
        receive(/* millis */ 50000, /* latitude */ 54);
        assertEquals(lookups, deviceMappingLookupCount());
        assertTrue(mappings().getMarksForDevice(device).isEmpty());
        map(mark);
        assertEquals(Collections.singleton(mark), mappings().getMarksForDevice(device));
        receive(/* millis */ 50000, /* latitude */ 54);
        assertNotNull(race.getTrack(mark).getLastRawFixAtOrBefore(time(/* millis */ 50000)));
    }

    @Test
    public void pingImprovementAndPreviouslyAcceptedReplacementStillWork() throws Exception {
        map(mark);
        receive(/* millis */ 40000, /* latitude */ 54);
        receive(/* millis */ 50000, /* latitude */ 54);
        assertEquals(time(/* millis */ 50000), race.getTrack(mark).getLastRawFix().getTimePoint());
        receive(/* millis */ 150000, /* latitude */ 54);
        receive(/* millis */ 50000, /* latitude */ 53);
        assertEquals(/* expected */ 53, race.getTrack(mark).getLastRawFixAtOrBefore(time(/* millis */ 50000)).getPosition().getLatDeg(),
                /* delta */ 0.00001);
        assertNull(race.getTrack(mark).getFirstRawFixAtOrAfter(time(/* millis */ 250000)));
        receive(/* millis */ 250000, /* latitude */ 54);
        assertNull(race.getTrack(mark).getFirstRawFixAtOrAfter(time(/* millis */ 250000)));
    }

    @Test
    public void anotherWriterCanExtendBoundsAfterCacheInitialization() throws Exception {
        map(mark);
        receive(/* millis */ 150000, /* latitude */ 54);
        receive(/* millis */ 900000, /* latitude */ 54);
        race.getTrack(mark).addGPSFix(fix(/* millis */ 900000, /* latitude */ 54));
        receive(/* millis */ 900000, /* latitude */ 53);
        assertEquals(/* expected */ 53, race.getTrack(mark).getLastRawFix().getPosition().getLatDeg(), /* delta */ 0.00001);
    }

    @Test
    public void newMarkMappingAndRevocationRefreshSameDeviceClassification() throws Exception {
        final RegattaLogDeviceMarkMappingEvent firstMapping = map(mark);
        receive(/* millis */ 150000, /* latitude */ 54);
        receive(/* millis */ 900000, /* latitude */ 54);
        map(secondMark);
        receive(/* millis */ 900000, /* latitude */ 54);
        assertNotNull(race.getTrack(secondMark).getLastRawFix());
        log.add(new RegattaLogRevokeEventImpl(author, firstMapping, "Remapped"));
        assertEquals(Collections.singleton(secondMark), mappings().getMarksForDevice(device));
    }

    @Test
    public void liveDelayResponseIsPreservedForRejectedMarkFixes() throws Exception {
        map(mark);
        receive(/* millis */ 150000, /* latitude */ 54);
        assertFalse(Util.isEmpty(listeners.get(device).fixesReceived(device,
                Collections.singleton(fix(/* millis */ 900000, /* latitude */ 54)),
                /* returnManeuverChanges */ false, /* returnLiveDelay */ true)));
    }

    @Test
    public void metricsDistinguishAvoidedLookupsFromCacheReuseAndLiveDelayBypass() throws Exception {
        log.add(new RegattaLogDeviceBoatMappingEventImpl(TimePoint.now(), author, mock(Boat.class), device,
                TimePoint.BeginningOfTime, TimePoint.EndOfTime));
        race.waitForLoadingToFinish();
        final Snapshot before = FixIngestionMetrics.snapshot();
        receive(/* millis */ 50000, /* latitude */ 54);
        map(mark);
        race.getOrCreateTrack(mark).addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        receive(/* millis */ 900000, /* latitude */ 54);
        receive(/* millis */ 900001, /* latitude */ 54);
        listeners.get(device).fixesReceived(device, Collections.singleton(fix(/* millis */ 900000, /* latitude */ 54)),
                /* returnManeuverChanges */ false, /* returnLiveDelay */ true);
        receive(/* millis */ 150000, /* latitude */ 53);
        receive(/* millis */ 900002, /* latitude */ 54);
        final Snapshot counts = FixIngestionMetrics.snapshot().since(before);
        assertEquals(/* expected */ 6, counts.get(Counter.CONSIDERED_FIXES));
        assertEquals(/* expected */ 1, counts.get(Counter.REJECTED_NO_MARK_MAPPING));
        assertEquals(/* expected */ 3, counts.get(Counter.REJECTED_MARK_SUMMARY));
        assertEquals(/* expected */ 2, counts.get(Counter.DEVICE_MAPPING_LOOKUPS));
        assertEquals(/* expected */ 1, counts.get(Counter.LIVE_DELAY_BYPASSES));
        assertEquals(/* expected */ 1, counts.get(Counter.SUMMARY_COLD_MISSES));
        assertEquals(/* expected */ 1, counts.get(Counter.SUMMARY_HITS));
        assertEquals(/* expected */ 1, counts.get(Counter.SUMMARY_STALE_MISSES));
        assertEquals(/* expected */ 1, counts.get(Counter.DEVICE_MAPPING_CACHE_MISSES));
        assertEquals(/* expected */ 1, counts.get(Counter.DEVICE_MAPPING_CACHE_HITS));
        assertTrue(counts.toString().contains("baselineDeviceMappingLookups=6"));
        assertNull(race.getTrack(mark).getFirstRawFixAtOrAfter(time(/* millis */ 900000)));
    }

    @Test
    public void disabledMetricsDoNotAccumulateButStillRejectFixes() throws Exception {
        map(mark);
        race.getOrCreateTrack(mark).addGPSFix(fix(/* millis */ 150000, /* latitude */ 54));
        final Snapshot before = FixIngestionMetrics.snapshot();
        metricsLogger.setLevel(Level.INFO);
        assertNull(FixIngestionMetrics.startBatch());
        receive(/* millis */ 900000, /* latitude */ 54);
        metricsLogger.setLevel(Level.FINE);
        assertEquals(/* expected */ 0, FixIngestionMetrics.snapshot().since(before).get(Counter.BATCHES));
        assertNull(race.getTrack(mark).getFirstRawFixAtOrAfter(time(/* millis */ 900000)));
    }

    @Test
    public void failedBatchRetainsCompletedDecisions() throws Exception {
        map(mark);
        final Timed brokenFix = mock(Timed.class);
        when(brokenFix.getTimePoint()).thenThrow(new IllegalStateException("Injected fix failure"));
        final Snapshot before = FixIngestionMetrics.snapshot();
        assertThrows(IllegalStateException.class, () -> listeners.get(device).fixesReceived(device,
                Arrays.asList(fix(/* millis */ 150000, /* latitude */ 54), brokenFix),
                /* returnManeuverChanges */ false, /* returnLiveDelay */ false));
        final Snapshot counts = FixIngestionMetrics.snapshot().since(before);
        assertEquals(/* expected */ 1, counts.get(Counter.BATCHES));
        assertEquals(/* expected */ 1, counts.get(Counter.FAILED_BATCHES));
        assertEquals(/* expected */ 2, counts.get(Counter.CONSIDERED_FIXES));
        assertEquals(/* expected */ 1, counts.get(Counter.DEVICE_MAPPING_LOOKUPS));
    }

    @Test
    public void finerBatchAndFineIntervalLogsRunOutsideDeviceMappingLocks() throws Exception {
        map(mark);
        final Field lockField = RegattaLogDeviceMappings.class.getDeclaredField("mappingsLock");
        lockField.setAccessible(true);
        final NamedReentrantReadWriteLock lock = (NamedReentrantReadWriteLock) lockField.get(mappings());
        final List<String> messages = new ArrayList<>();
        final Handler handler = new Handler() {
            @Override
            public void publish(final LogRecord record) {
                assertEquals(/* expected */ 0, lock.getReadHoldCount());
                assertFalse(lock.isWriteLockedByCurrentThread());
                messages.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        metricsLogger.setLevel(Level.FINER);
        metricsLogger.addHandler(handler);
        try {
            final Snapshot before = FixIngestionMetrics.snapshot();
            receive(/* millis */ 150000, /* latitude */ 54);
            FixIngestionMetrics.logSince(before, "import=test phase=sensor-stream");
            assertTrue(messages.stream().anyMatch(message -> message.startsWith("Fix ingestion batch race=")
                    && message.contains("DEVICE_MAPPING_LOOKUPS=1")));
            assertTrue(messages.stream().anyMatch(message -> message.startsWith("Fix ingestion interval import=test")
                    && message.contains("baselineDeviceMappingLookups=1")));
        } finally {
            metricsLogger.removeHandler(handler);
        }
    }

    private RegattaLogDeviceMarkMappingEvent map(final Mark target) throws InterruptedException {
        return map(target, device);
    }

    private RegattaLogDeviceMarkMappingEvent map(final Mark target, final DeviceIdentifier mappedDevice) throws InterruptedException {
        final RegattaLogDeviceMarkMappingEvent event = new RegattaLogDeviceMarkMappingEventImpl(TimePoint.now(), author,
                target, mappedDevice, TimePoint.BeginningOfTime, TimePoint.EndOfTime);
        log.add(event);
        race.waitForLoadingToFinish();
        return event;
    }

    private void receive(final long millis, final double latitude) {
        listeners.get(device).fixesReceived(device, Collections.singleton(fix(millis, latitude)),
                /* returnManeuverChanges */ false, /* returnLiveDelay */ false);
    }

    private GPSFix fix(final long millis, final double latitude) {
        return new GPSFixImpl(new DegreePosition(latitude, /* lngDeg */ 10), time(millis));
    }

    private TimePoint time(final long millis) {
        return TimePoint.of(millis);
    }

    private RegattaLogDeviceMappings<?> mappings() throws Exception {
        final Field field = FixLoaderAndTracker.class.getDeclaredField("deviceMappings");
        field.setAccessible(true);
        return (RegattaLogDeviceMappings<?>) field.get(loader);
    }

    /** Allows assertions on actual device hashing without exposing the production snapshot map. */
    private static class CountingDeviceIdentifier extends SmartphoneImeiIdentifierImpl {
        private static final long serialVersionUID = 8870855442919373596L;
        private final AtomicInteger hashCalls = new AtomicInteger();
        private final transient Runnable firstHashAction;

        private CountingDeviceIdentifier(final String imei, final Runnable firstHashAction) {
            super(imei);
            this.firstHashAction = firstHashAction;
        }

        @Override
        public int hashCode() {
            if (hashCalls.incrementAndGet() == 1 && firstHashAction != null) {
                firstHashAction.run();
            }
            return super.hashCode();
        }
    }

    private static void await(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(/* timeout */ 5, TimeUnit.SECONDS));
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private long deviceMappingLookupCount() {
        return FixIngestionMetrics.snapshot().get(Counter.DEVICE_MAPPING_LOOKUPS);
    }
}
