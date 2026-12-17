package com.sap.sailing.gwt.ui.client.shared.racemap;

import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Map.Entry;

import com.google.gwt.core.client.GWT;
import com.sap.sailing.domain.common.dto.CompetitorDTO;
import com.sap.sailing.domain.common.dto.CompetitorWithBoatDTO;
import com.sap.sailing.gwt.ui.client.NumberFormatterFactory;
import com.sap.sailing.gwt.ui.client.StringMessages;
import com.sap.sailing.gwt.ui.client.shared.racemap.QuickFlagDataProvider.QuickFlagDataListener;
import com.sap.sailing.gwt.ui.shared.GPSFixDTOWithSpeedWindTackAndLegType;
import com.sap.sailing.gwt.ui.shared.QuickRankDTO;
import com.sap.sse.common.Util;

/**
 * Manages the collection of all {@link CompetitorInfoOverlay} objects shown in the {@link RaceMap}. In particular, it
 * keeps track of the information used for the text in the overlays and allows for incremental updates, e.g., if a
 * competitor's rank has been updated. It can act as a {@link QuickFlagDataListener} and as such be subscribed for rank
 * changes, e.g., with a {@link QuickFlagDataProvider}. It will track all rank updates for any competitor whose info
 * overlay is managed by this instance.
 * <p>
 * 
 * Competitor positions are expected to be explicitly announced by calling
 * {@link #updatePosition(CompetitorDTO, GPSFixDTOWithSpeedWindTackAndLegType, long, Double)} in case new position data is
 * known. That same fix provides fallback speed when the flag data provider has no preferred speed. Keeping the
 * displayed fix allows a source change, such as closing the leaderboard during paused replay, to update the text
 * immediately without another track-cache search or interpolation.
 * 
 * @author Axel Uhl (d043530)
 *
 */
public class CompetitorInfoOverlays implements QuickFlagDataListener {
    private final RaceMap raceMap;
    
    /**
     * html5 canvases used for competitor info display on the map; keys are the competitor IDs as strings
     */
    private final Map<String, CompetitorInfoOverlay> competitorInfoOverlays;
    
    /**
     * keys are the competitor IDs as strings
     */
    private final Map<String, Integer> ranks;
    
    /**
     * Speed sources for visible overlays only; keys are the competitor IDs as strings.
     */
    private final Map<String, DisplayedSpeed> speedsInKnots;

    /**
     * Speed sources for one displayed information overlay. {@link #setPositionFix(GPSFixDTOWithSpeedWindTackAndLegType)}
     * receives the fix already selected for its position, so retaining it adds no GPS lookup or interpolation.
     * {@link #setPreferredSpeedInKnots(Double)} accepts provider notifications; null withdraws the preferred speed
     * and immediately exposes the displayed fix's speed, even when replay is paused. The fallback is read only
     * when needed, and an unavailable GPS speed remains unavailable rather than retaining an older value.
     */
    static class DisplayedSpeed {
        private Double preferredSpeedInKnots;
        private GPSFixDTOWithSpeedWindTackAndLegType positionFix;

        void setPositionFix(final GPSFixDTOWithSpeedWindTackAndLegType positionFix) {
            this.positionFix = positionFix;
        }

        void setPreferredSpeedInKnots(final Double preferredSpeedInKnots) {
            this.preferredSpeedInKnots = preferredSpeedInKnots;
        }

        Double getSpeedInKnots() {
            final Double result;
            if (preferredSpeedInKnots != null) {
                result = preferredSpeedInKnots;
            } else {
                result = positionFix == null || positionFix.speedWithBearing == null ? null : positionFix.speedWithBearing.speedInKnots;
            }
            return result;
        }
    }

    private final StringMessages stringMessages;
    
    public CompetitorInfoOverlays(RaceMap raceMap, final StringMessages stringMessages) {
        competitorInfoOverlays = new HashMap<>();
        ranks = new HashMap<>();
        speedsInKnots = new HashMap<>();
        this.stringMessages = stringMessages;
        this.raceMap = raceMap;
    }
    
    public CompetitorInfoOverlay createCompetitorInfoOverlay(final int zIndex, final CompetitorDTO competitorDTO,
            final GPSFixDTOWithSpeedWindTackAndLegType gpsFixDTO, final Integer rank, final Double speed, final long timeForPositionTransitionMillis) {
        final CompetitorInfoOverlay result = new CompetitorInfoOverlay(raceMap.getMap(), zIndex,
                raceMap.getCompetitorSelection().getColor(competitorDTO, raceMap.getRaceIdentifier()),
                /* info text */ "", raceMap.getCoordinateSystem());
        competitorInfoOverlays.put(competitorDTO.getIdAsString(), result);
        final DisplayedSpeed displayedSpeed = new DisplayedSpeed();
        displayedSpeed.setPreferredSpeedInKnots(speed);
        displayedSpeed.setPositionFix(gpsFixDTO);
        speedsInKnots.put(competitorDTO.getIdAsString(), displayedSpeed);
        ranks.put(competitorDTO.getIdAsString(), rank);
        result.setInfoText(createInfoText(competitorDTO));
        updatePosition(competitorDTO, gpsFixDTO, timeForPositionTransitionMillis, speed);
        return result;
    }
    
    /**
     * Removes the {@link CompetitorInfoOverlay} for the competitor specified as {@code competitorDTO} from the map and
     * from this structure.
     */
    public void remove(final CompetitorWithBoatDTO competitorDTO) {
        remove(competitorDTO.getIdAsString());
    }
    
    public void remove(final String competitorIdAsString) {
        CompetitorInfoOverlay overlay = competitorInfoOverlays.remove(competitorIdAsString);
        if (overlay != null) {
            overlay.removeFromMap();
        }
        ranks.remove(competitorIdAsString);
        speedsInKnots.remove(competitorIdAsString);
    }
    
    public CompetitorInfoOverlay get(final CompetitorDTO competitorDTO) {
        return competitorInfoOverlays.get(competitorDTO.getIdAsString());
    }
    
    public Iterable<CompetitorInfoOverlay> getCompetitorInfoOverlays() {
        return competitorInfoOverlays.values();
    }
    
    private Double getLastSpeedInKnots(final CompetitorDTO competitorDTO) {
        final DisplayedSpeed speed = speedsInKnots.get(competitorDTO.getIdAsString());
        return speed == null ? null : speed.getSpeedInKnots();
    }

    public void removeTransitions() {
        for (CompetitorInfoOverlay infoOverlay : getCompetitorInfoOverlays()) {
            infoOverlay.removeCanvasPositionAndRotationTransition();
        }
    }
    
    /**
     * Updates the competitor's position data and, if the competitor has an overlay managed by this instance,
     * adjusts the overlay's position on the map using the transition timeout specified by
     * {@code timeForPositionTransitionMillis}. Reuses the supplied fix for fallback speed; only a changed effective
     * speed requires rebuilding the text. No additional cached-fix selection is necessary.
     * The preferred speed is supplied again to account for a replaced flag data provider as well as its notifications.
     */
    public void updatePosition(final CompetitorDTO competitorDTO, final GPSFixDTOWithSpeedWindTackAndLegType gpsFixDTO,
            final long timeForPositionTransitionMillis, final Double preferredSpeedInKnots) {
        final CompetitorInfoOverlay overlay = competitorInfoOverlays.get(competitorDTO.getIdAsString());
        if (overlay != null) {
            final DisplayedSpeed speed = speedsInKnots.get(competitorDTO.getIdAsString());
            final Double oldSpeed = speed.getSpeedInKnots();
            speed.setPositionFix(gpsFixDTO);
            speed.setPreferredSpeedInKnots(preferredSpeedInKnots);
            if (!Util.equalsWithNull(oldSpeed, speed.getSpeedInKnots())) {
                overlay.setInfoText(createInfoText(competitorDTO));
            }
            overlay.setPosition(gpsFixDTO.position, timeForPositionTransitionMillis);
            overlay.draw();
        }
    }

    /**
     * Produces a text for the competitor info window for competitor {@code competitorDTO} based on the contents
     * of {@link #ranks} and {@link #speedsInKnots}. If no {@link #ranks} entry exists, no rank is shown. However,
     * a {@link #speedsInKnots} is required in order to produce the speed/course information.
     */
    private String createInfoText(CompetitorDTO competitorDTO) {
        final StringBuilder infoText = new StringBuilder();
        infoText.append(competitorDTO.getShortInfo()).append("\n");
        final Double lastSpeedInKnots = getLastSpeedInKnots(competitorDTO);
        if (lastSpeedInKnots != null) {
            infoText.append(NumberFormatterFactory.getDecimalFormat(1).format(lastSpeedInKnots)).append(" ")
                    .append(stringMessages.knotsUnit()).append("\n");
        } else {
            GWT.log("Warning: no speed could be determined for competitor "+competitorDTO.getName());
        }
        final Integer rank = ranks.get(competitorDTO.getIdAsString());
        if (rank != null && rank != 0) {
            infoText.append(stringMessages.rank()).append(" : ").append(rank);
        }
        return infoText.toString();
    }

    public Iterable<String> getCompetitorIdsAsStrings() {
        return Collections.unmodifiableCollection(competitorInfoOverlays.keySet());
    }

    /**
     * Removes all overlays managed by this structure from the map and from this structure
     */
    public void clear() {
        for (final Iterator<Entry<String, CompetitorInfoOverlay>> i=competitorInfoOverlays.entrySet().iterator(); i.hasNext(); ) {
            final Entry<String, CompetitorInfoOverlay> e = i.next();
            e.getValue().removeFromMap();
            i.remove();
        }
        speedsInKnots.clear();
        ranks.clear();
    }

    /**
     * @param quickRanks
     *            uses the {@link QuickRankDTO#oneBasedRank} and {@link QuickRankDTO#competitor} fields
     */
    @Override
    public void rankChanged(String competitorIdAsString, QuickRankDTO oldQuickRank, QuickRankDTO quickRanks) {
        final CompetitorInfoOverlay competitorInfoOverlay = competitorInfoOverlays.get(competitorIdAsString);
        ranks.put(competitorIdAsString, quickRanks.oneBasedRank);
        if (competitorInfoOverlay != null) {
            competitorInfoOverlay.setInfoText(createInfoText(quickRanks.competitor));
            competitorInfoOverlay.draw();
        }
    }

    @Override
    public void speedInKnotsChanged(final CompetitorDTO competitorDTO, final Double quickSpeedInKnots) {
        final String competitorId = competitorDTO.getIdAsString();
        final CompetitorInfoOverlay competitorInfoOverlay = competitorInfoOverlays.get(competitorId);
        if (competitorInfoOverlay != null) {
            final DisplayedSpeed speed = speedsInKnots.get(competitorId);
            final Double oldSpeed = speed.getSpeedInKnots();
            speed.setPreferredSpeedInKnots(quickSpeedInKnots);
            if (!Util.equalsWithNull(oldSpeed, speed.getSpeedInKnots())) {
                competitorInfoOverlay.setInfoText(createInfoText(competitorDTO));
                competitorInfoOverlay.draw();
            }
        }
    }
}
