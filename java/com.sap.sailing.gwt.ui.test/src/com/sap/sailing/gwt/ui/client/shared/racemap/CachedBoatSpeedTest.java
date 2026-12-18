package com.sap.sailing.gwt.ui.client.shared.racemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sap.sailing.domain.common.dto.CompetitorDTO;
import com.sap.sailing.gwt.ui.client.shared.racemap.FixesAndTails.PositionRequest;
import com.sap.sailing.gwt.ui.shared.GPSFixDTOWithSpeedWindTackAndLegType;
import com.sap.sailing.gwt.ui.shared.GPSFixDTOWithSpeedWindTackAndLegTypeIterable;
import com.sap.sailing.gwt.ui.shared.SpeedWithBearingDTO;
import com.sap.sailing.gwt.ui.shared.WindDTO;
import com.sap.sse.common.Util.Pair;
import com.sap.sse.common.impl.DegreePosition;

/**
 * Exercises time selection using the real track cache and its request/response bookkeeping. A cached replay
 * can request no new positions, and a later response can contain only an earlier tail segment. Neither case
 * permits replacing the speed for the displayed time with the last speed received from the server.
 */
public class CachedBoatSpeedTest {
    private final CompetitorDTO competitor = QuickFlagSpeedTest.createCompetitor();
    private final FixesAndTails cache = new FixesAndTails(/* coordinateSystem */ null);

    @Test
    public void replayWithinCachedTrackUsesDisplayedTimeWithoutNewFixes() {
        loadTrack();
        final Date displayedTime = new Date(/* date */ 1500);
        final Pair<PositionRequest, PositionRequest> requests = cache.computeFromAndTo(displayedTime,
                Collections.singletonList(competitor), /* effectiveTailLengthInMilliseconds */ 500,
                /* transitionTimeInMillis */ -1, /* detailType */ null);
        requests.getA().executeWithTimeRanges((from, to) -> {
            assertTrue(from.isEmpty());
            assertTrue(to.isEmpty());
        });
        requests.getA().processResponse(Collections.emptyMap());
        final GPSFixDTOWithSpeedWindTackAndLegType selected = cache.getBoatFix(competitor, displayedTime);
        assertEquals(displayedTime, selected.timepoint);
        assertEquals(/* expected */ 4.0, selected.speedWithBearing.speedInKnots, /* delta */ 0.000001);
        assertEquals(/* expected */ 1.5, selected.position.getLatDeg(), /* delta */ 0.000001);
        assertEquals(/* expected */ 8.0, cache.getBoatFix(competitor, new Date(/* date */ 2500)).speedWithBearing.speedInKnots,
                /* delta */ 0.000001);
        assertEquals(/* expected */ 4.0, cache.getBoatFix(competitor, displayedTime).speedWithBearing.speedInKnots,
                /* delta */ 0.000001);
    }

    @Test
    public void lateEarlierTailSegmentDoesNotDetermineSpeedAtDisplayedTime() {
        final Pair<PositionRequest, PositionRequest> requests = cache.computeFromAndTo(new Date(/* date */ 3000),
                Collections.singletonList(competitor), /* effectiveTailLengthInMilliseconds */ 2000,
                /* transitionTimeInMillis */ -1, /* detailType */ null);
        requests.getA().executeWithTimeRanges((from, to) -> {
            assertEquals(new Date(/* date */ 3000), from.get(competitor.getIdAsString()));
        });
        requests.getA().processResponse(Collections.singletonMap(competitor,
                new GPSFixDTOWithSpeedWindTackAndLegTypeIterable(Collections.singletonList(
                        fix(/* millis */ 3000, /* knots */ 10)))));
        requests.getB().executeForNonEmptyTimeRanges((from, to) -> {
            assertEquals(new Date(/* date */ 1000), from.get(competitor.getIdAsString()));
            assertEquals(new Date(/* date */ 3000), to.get(competitor.getIdAsString()));
        });
        requests.getB().processResponse(Collections.singletonMap(competitor,
                new GPSFixDTOWithSpeedWindTackAndLegTypeIterable(Arrays.asList(
                        fix(/* millis */ 1000, /* knots */ 2), fix(/* millis */ 2000, /* knots */ 6)))));
        assertEquals(/* expected */ 8.0, cache.getBoatFix(competitor, new Date(/* date */ 2500)).speedWithBearing.speedInKnots,
                /* delta */ 0.000001);
        assertEquals(/* expected */ 10.0, cache.getBoatFix(competitor, new Date(/* date */ 3000)).speedWithBearing.speedInKnots,
                /* delta */ 0.000001);
    }

    @Test
    public void exactAndEndpointSelectionMatchesBoatPositionSelection() {
        loadTrack();
        final List<GPSFixDTOWithSpeedWindTackAndLegType> fixes = cache.getFixes(competitor);
        assertSame(fixes.get(/* index */ 0), cache.getBoatFix(competitor, new Date(/* date */ 500)));
        assertSame(fixes.get(/* index */ 1), cache.getBoatFix(competitor, new Date(/* date */ 2000)));
        assertSame(fixes.get(/* index */ 2), cache.getBoatFix(competitor, new Date(/* date */ 3500)));
    }

    @Test
    public void emptyCacheHasNoSpeedToPublish() {
        assertNull(cache.getBoatFix(competitor, new Date(/* date */ 1500)));
    }

    private void loadTrack() {
        final Pair<PositionRequest, PositionRequest> requests = cache.computeFromAndTo(new Date(/* date */ 3000),
                Collections.singletonList(competitor), /* effectiveTailLengthInMilliseconds */ 2000,
                /* transitionTimeInMillis */ -1, /* detailType */ null);
        requests.getB().executeForNonEmptyTimeRanges((from, to) -> {
            assertEquals(new Date(/* date */ 1000), from.get(competitor.getIdAsString()));
        });
        requests.getB().processResponse(Collections.singletonMap(competitor,
                new GPSFixDTOWithSpeedWindTackAndLegTypeIterable(Arrays.asList(fix(/* millis */ 1000, /* knots */ 2),
                        fix(/* millis */ 2000, /* knots */ 6), fix(/* millis */ 3000, /* knots */ 10)))));
    }

    private GPSFixDTOWithSpeedWindTackAndLegType fix(final long millis, final double knots) {
        return new GPSFixDTOWithSpeedWindTackAndLegType(new Date(millis),
                new DegreePosition(millis / 1000.0, /* lngDeg */ 0), new SpeedWithBearingDTO(knots, /* bearingInDegrees */ 90),
                /* optionalTrueHeading */ null, /* wind */ (WindDTO) null, /* tack */ null,
                /* legType */ null, /* extrapolated */ false);
    }
}
