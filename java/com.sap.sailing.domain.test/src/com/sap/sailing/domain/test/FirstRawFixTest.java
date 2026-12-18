package com.sap.sailing.domain.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.sap.sailing.domain.base.Mark;
import com.sap.sailing.domain.base.impl.MarkImpl;
import com.sap.sailing.domain.common.tracking.GPSFix;
import com.sap.sailing.domain.common.tracking.impl.GPSFixImpl;
import com.sap.sailing.domain.shared.tracking.Track;
import com.sap.sailing.domain.tracking.impl.DynamicGPSFixTrackImpl;
import com.sap.sse.common.TimePoint;
import com.sap.sse.common.impl.DegreePosition;

/**
 * Verifies that {@link Track#getFirstRawFix()} returns the earliest recorded fix even when the track's validity
 * filter excludes it. A raw boundary must describe the stored fixes, whereas a lookup in the smoothened track may
 * skip outliers or find no usable fixes at all. Real GPS tracks exercise the distinction with geographically distant
 * fixes recorded one second apart, requiring an implausible speed between them.
 */
public class FirstRawFixTest {
    private final TimePoint start = TimePoint.of(/* millis */ 100000);
    private final DynamicGPSFixTrackImpl<Mark> track = new DynamicGPSFixTrackImpl<>(new MarkImpl("Mark"),
            /* millisecondsOverWhichToAverage */ 10000);

    @Test
    public void emptyTrackHasNoFirstRawFix() {
        assertNull(track.getFirstRawFix());
    }

    @Test
    public void firstRawFixIncludesOutlierBeforeValidFix() {
        addTwoOutliers();
        // This fix has no neighbor within the ten-second averaging interval and is therefore valid.
        final GPSFix laterValidFix = fix(/* millisAfterStart */ 12000, /* latitude */ 54);
        assertTrue(track.addGPSFix(laterValidFix));
        assertEquals(laterValidFix.getTimePoint(), track.getFirstFixAtOrAfter(start).getTimePoint(),
                "The smoothened track must skip the initial outliers");
        final GPSFix firstRawFix = track.getFirstRawFix();
        assertNotNull(firstRawFix);
        assertEquals(start, firstRawFix.getTimePoint(), "The raw track must retain its earliest outlier");
    }

    @Test
    public void firstRawFixExistsWhenAllFixesAreOutliers() {
        addTwoOutliers();
        assertNull(track.getFirstFixAtOrAfter(start), "The smoothened track must contain no usable fixes");
        final GPSFix firstRawFix = track.getFirstRawFix();
        assertNotNull(firstRawFix, "A nonempty raw track must not be mistaken for an empty track");
        assertEquals(start, firstRawFix.getTimePoint());
    }

    private void addTwoOutliers() {
        assertTrue(track.addGPSFix(fix(/* millisAfterStart */ 0, /* latitude */ -54)));
        assertTrue(track.addGPSFix(fix(/* millisAfterStart */ 1000, /* latitude */ 54)));
    }

    private GPSFix fix(final long millisAfterStart, final double latitude) {
        return new GPSFixImpl(new DegreePosition(latitude, /* lngDeg */ 10), start.plus(millisAfterStart));
    }
}
