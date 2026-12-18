package com.sap.sailing.gwt.ui.shared;

import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gwt.user.client.rpc.IsSerializable;
import com.sap.sailing.domain.common.MaxPointsReason;
import com.sap.sailing.domain.common.dto.LeaderboardEntryDTO;
import com.sap.sse.common.Util;

public class RegattaScoreCorrectionDTO implements IsSerializable {
    /**
     * An official result for one competitor in one race, as supplied by a result importer. {@link #getScore()}
     * contains the race points after applying the column factor and any "one stays one" adjustment, but before
     * discarding. It therefore uses the same units as {@link LeaderboardEntryDTO#totalPoints}, even for medal races
     * and weighted slalom races. For example, an official score of 29 in a factor-two, one-stays-one column compares
     * directly with a local total of 29, including when both results are discarded.
     * <p>
     * Inverse scaling belongs at the point where an imported score is stored as a correction, not in the comparison
     * or display of official and local results. {@link #differsFrom(LeaderboardEntryDTO)} compares the race points
     * as well as the net contribution so that different discarded scores are not hidden by their identical zeros.
     */
    public static class ScoreCorrectionEntryDTO implements IsSerializable {
        private Double score;
        private Boolean discarded;
        private MaxPointsReason maxPointsReason;
        
        public ScoreCorrectionEntryDTO() {}

        public ScoreCorrectionEntryDTO(Double score, Boolean discarded, MaxPointsReason maxPointsReason) {
            super();
            this.score = score;
            this.discarded = discarded;
            this.maxPointsReason = maxPointsReason;
        }

        public Double getScore() {
            return score;
        }

        /**
         * The contribution to the series total: zero if discarded, otherwise {@link #getScore()}. A {@code null}
         * discard flag means that the provider does not supply discard information, so the contribution is unknown.
         */
        public Double getNetPoints() {
            return discarded == null ? null : discarded ? Double.valueOf(/* d */ 0) : score;
        }

        /**
         * Compares this official result with a local leaderboard entry in weighted race-point units. A missing
         * local entry is treated as an empty result, and a {@code null} reason is equivalent to
         * {@link MaxPointsReason#NONE}. If the provider does not supply discard information, only the race points
         * and reason can be compared. Otherwise, compare both the net points and the discard flag, including for
         * zero-point races where a change of discard state would not change the net points.
         *
         * @param localEntry
         *            the existing result, or {@code null} if the local row or race entry is missing
         */
        public boolean differsFrom(final LeaderboardEntryDTO localEntry) {
            final Double localTotalPoints = localEntry == null ? null : localEntry.totalPoints;
            final Double localNetPoints = localEntry == null ? null : localEntry.netPoints;
            final MaxPointsReason localReason = localEntry == null || localEntry.reasonForMaxPoints == null
                    ? MaxPointsReason.NONE : localEntry.reasonForMaxPoints;
            final MaxPointsReason officialReason = maxPointsReason == null ? MaxPointsReason.NONE : maxPointsReason;
            final boolean localDiscarded = localEntry != null && localEntry.discarded;
            return !Util.equalsWithNull(score, localTotalPoints) || officialReason != localReason
                    || (discarded != null && (!Util.equalsWithNull(getNetPoints(), localNetPoints)
                            || discarded.booleanValue() != localDiscarded));
        }

        public Boolean isDiscarded() {
            return discarded;
        }

        public MaxPointsReason getMaxPointsReason() {
            return maxPointsReason;
        }
    }
    
    private String providerName;
    
    /**
     * Key is the race name or number as String; values are maps whose key is the sailID.
     */
    private LinkedHashMap<String, Map<String, ScoreCorrectionEntryDTO>> scoreCorrectionsByRaceNameOrNumber;
    
    public RegattaScoreCorrectionDTO() {}
    
    /**
     * @param scoreCorrectionsByRaceNameOrNumber
     *            Key is the race name or number as String; values are maps whose key is the sailID.
     */
    public RegattaScoreCorrectionDTO(String providerName,
            LinkedHashMap<String, Map<String, ScoreCorrectionEntryDTO>> scoreCorrectionsByRaceNameOrNumber) {
        super();
        this.providerName = providerName;
        this.scoreCorrectionsByRaceNameOrNumber = scoreCorrectionsByRaceNameOrNumber;
    }

    public String getProviderName() {
        return providerName;
    }
    
    public LinkedHashMap<String, Map<String, ScoreCorrectionEntryDTO>> getScoreCorrectionsByRaceNameOrNumber() {
        return scoreCorrectionsByRaceNameOrNumber;
    }
}
