package com.sap.sailing.gwt.ui.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.sap.sailing.domain.common.MaxPointsReason;
import com.sap.sailing.domain.common.ScoringSchemeType;
import com.sap.sailing.domain.common.dto.LeaderboardEntryDTO;
import com.sap.sailing.gwt.ui.shared.RegattaScoreCorrectionDTO.ScoreCorrectionEntryDTO;

/**
 * Exercises the comparison used by the result-import dialog without requiring a browser. The examples combine
 * the weighted-score regression from bug5857 with bug6376's different discarded scores; both requirements must
 * hold at the same time. The 10-point medal result and 29-point discarded DNF also occur in the published
 * Manage2Sail results for the 2023 Worlds 470 and the 2025 Youth Worlds female windsurfing, respectively.
 */
public class ScoreCorrectionComparisonTest {
    @Test
    public void equalMedalRaceScoresUseWeightedPoints() {
        final double weightedScore = ScoringSchemeType.getScaledScore(/* columnFactor */ 2, /* unscaledScore */ 5,
                /* oneAlwaysStaysOne */ false);
        final LeaderboardEntryDTO local = localEntry(weightedScore, /* discarded */ false, MaxPointsReason.NONE);
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 10.0,
                /* discarded */ false, MaxPointsReason.NONE);
        assertFalse(official.differsFrom(local));
        assertEquals(local.totalPoints, official.getScore());
        assertEquals(local.netPoints, official.getNetPoints());
    }

    @Test
    public void equalOneStaysOneScoresMatchWhetherCountedOrDiscarded() {
        final double weightedScore = ScoringSchemeType.getScaledScore(/* columnFactor */ 2, /* unscaledScore */ 15,
                /* oneAlwaysStaysOne */ true);
        for (final boolean discarded : new boolean[] { false, true }) {
            final LeaderboardEntryDTO local = localEntry(weightedScore, discarded, MaxPointsReason.DNF);
            final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 29.0,
                    discarded, MaxPointsReason.DNF);
            assertFalse(official.differsFrom(local));
            assertEquals(local.totalPoints, official.getScore());
            assertEquals(local.netPoints, official.getNetPoints());
        }
    }

    @Test
    public void differentDiscardedScoresStillHighlight() {
        final LeaderboardEntryDTO local = localEntry(/* totalPoints */ 22.0, /* discarded */ true, MaxPointsReason.NONE);
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 16.0,
                /* discarded */ true, MaxPointsReason.NONE);
        assertEquals(local.netPoints, official.getNetPoints());
        assertTrue(official.differsFrom(local));
    }

    @Test
    public void differentDiscardedWeightedScoresStillHighlight() {
        final double weightedScore = ScoringSchemeType.getScaledScore(/* columnFactor */ 2, /* unscaledScore */ 15,
                /* oneAlwaysStaysOne */ true);
        final LeaderboardEntryDTO local = localEntry(weightedScore, /* discarded */ true, MaxPointsReason.DNF);
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 27.0,
                /* discarded */ true, MaxPointsReason.DNF);
        assertEquals(local.netPoints, official.getNetPoints());
        assertTrue(official.differsFrom(local));
    }

    @Test
    public void differentCountedScoresHighlight() {
        final LeaderboardEntryDTO local = localEntry(/* totalPoints */ 10.0, /* discarded */ false, MaxPointsReason.NONE);
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 12.0,
                /* discarded */ false, MaxPointsReason.NONE);
        assertTrue(official.differsFrom(local));
    }

    @Test
    public void fractionalAndZeroScoresCompareWithoutInverseScaling() {
        for (final double score : new double[] { 0, 1, 2.5, 24.5 }) {
            final LeaderboardEntryDTO local = localEntry(score, /* discarded */ false, MaxPointsReason.NONE);
            final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(score,
                    /* discarded */ false, MaxPointsReason.NONE);
            assertFalse(official.differsFrom(local));
        }
    }

    @Test
    public void reasonChangesHighlightEvenWhenPointsAgree() {
        final LeaderboardEntryDTO local = localEntry(/* totalPoints */ 29.0, /* discarded */ true, MaxPointsReason.DNF);
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 29.0,
                /* discarded */ true, MaxPointsReason.DNS);
        assertTrue(official.differsFrom(local));
    }

    @Test
    public void nullAndNoneReasonsAreEquivalentInBothDirections() {
        final LeaderboardEntryDTO local = localEntry(/* totalPoints */ 10.0, /* discarded */ false,
                /* reason */ null);
        final ScoreCorrectionEntryDTO explicitNone = new ScoreCorrectionEntryDTO(/* score */ 10.0,
                /* discarded */ false, MaxPointsReason.NONE);
        assertFalse(explicitNone.differsFrom(local));
        local.reasonForMaxPoints = MaxPointsReason.NONE;
        final ScoreCorrectionEntryDTO noReason = new ScoreCorrectionEntryDTO(/* score */ 10.0,
                /* discarded */ false, /* maxPointsReason */ null);
        assertFalse(noReason.differsFrom(local));
    }

    @Test
    public void missingLocalEntryStillHighlightsOfficialResult() {
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 29.0,
                /* discarded */ true, MaxPointsReason.DNF);
        assertTrue(official.differsFrom(/* localEntry */ null));
        assertTrue(official.differsFrom(new LeaderboardEntryDTO()));
    }

    @Test
    public void missingPointsAreComparedWithoutUnboxingNull() {
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ null,
                /* discarded */ false, MaxPointsReason.NONE);
        assertNull(official.getNetPoints());
        assertFalse(official.differsFrom(/* localEntry */ null));
        assertFalse(official.differsFrom(new LeaderboardEntryDTO()));
        assertTrue(official.differsFrom(localEntry(/* totalPoints */ 10.0, /* discarded */ false, MaxPointsReason.NONE)));
        final ScoreCorrectionEntryDTO reasonOnly = new ScoreCorrectionEntryDTO(/* score */ null,
                /* discarded */ false, MaxPointsReason.DNF);
        assertTrue(reasonOnly.differsFrom(/* localEntry */ null));
    }

    @Test
    public void discardStateChangesHighlightEvenForZeroPoints() {
        for (final double score : new double[] { 0, 29 }) {
            final LeaderboardEntryDTO local = localEntry(score, /* discarded */ false, MaxPointsReason.NONE);
            final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(score,
                    /* discarded */ true, MaxPointsReason.NONE);
            assertTrue(official.differsFrom(local));
        }
    }

    @Test
    public void knownNetPointDifferencesHighlight() {
        final LeaderboardEntryDTO local = localEntry(/* totalPoints */ 29.0, /* discarded */ true, MaxPointsReason.DNF);
        local.netPoints = 29.0;
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 29.0,
                /* discarded */ true, MaxPointsReason.DNF);
        assertTrue(official.differsFrom(local));
    }

    @Test
    public void unknownDiscardStateDoesNotInventADiscardDifference() {
        final ScoreCorrectionEntryDTO official = new ScoreCorrectionEntryDTO(/* score */ 29.0,
                /* discarded */ null, MaxPointsReason.DNF);
        assertNull(official.getNetPoints());
        for (final boolean discarded : new boolean[] { false, true }) {
            assertFalse(official.differsFrom(localEntry(/* totalPoints */ 29.0, discarded, MaxPointsReason.DNF)));
            assertTrue(official.differsFrom(localEntry(/* totalPoints */ 27.0, discarded, MaxPointsReason.DNF)));
        }
    }

    private LeaderboardEntryDTO localEntry(final Double totalPoints, final boolean discarded, final MaxPointsReason reason) {
        final LeaderboardEntryDTO result = new LeaderboardEntryDTO();
        result.totalPoints = totalPoints;
        result.netPoints = discarded ? Double.valueOf(/* d */ 0) : totalPoints;
        result.discarded = discarded;
        result.reasonForMaxPoints = reason;
        return result;
    }
}
