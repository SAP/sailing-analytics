package com.sap.sailing.selenium.test.leaderboardedit;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;

import com.sap.sailing.selenium.core.SeleniumTestCase;
import com.sap.sailing.selenium.pages.PageObject;
import com.sap.sailing.selenium.pages.leaderboardedit.LeaderboardEditingPage;
import com.sap.sailing.selenium.pages.leaderboardedit.MatchAndApplyScoreCorrectionsDialogPO;
import com.sap.sailing.selenium.test.AbstractSeleniumTest;

/**
 * End-to-end coverage of bugs 5857 and 6376 through the real XRR provider, GWT comparison dialog and save RPC.
 * The test-support fixture uses corrected scores instead of tracked races and a bundled synthetic XRR document.
 * This makes the test reproducible without access to a live scoring provider. The five competitors cover
 * equal medal/one-stays-one scores, different discarded weighted and ordinary scores, a reason change, and a
 * counted-score change. Maven's Selenium module discovers this class using its normal {@code Test*} convention.
 */
public class TestScoreCorrectionImport extends AbstractSeleniumTest {
    private static final String LEADERBOARD = "ScoreCorrectionImportTest";
    private static final String PROVIDER = "Selenium XRR score correction fixture";
    private static final String FIXTURE_PATH = "sailingserver/test-support/score-correction-fixture";

    @Override
    @BeforeEach
    public void setUp() {
        clearState(getContextRoot());
        super.setUp();
        installFixture();
    }

    private void installFixture() {
        try {
            final HttpURLConnection connection = (HttpURLConnection) new URL(getContextRoot() + FIXTURE_PATH).openConnection();
            try {
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(/* timeout */ 10000);
                connection.setReadTimeout(/* timeout */ 30000);
                assertEquals(HttpURLConnection.HTTP_NO_CONTENT, connection.getResponseCode(), "Installing score correction fixture");
            } finally {
                connection.disconnect();
            }
        } catch (final IOException e) {
            throw new IllegalStateException("Cannot install score correction fixture", e);
        }
    }

    private MatchAndApplyScoreCorrectionsDialogPO openComparison() {
        return LeaderboardEditingPage.goToPage(LEADERBOARD, getWebDriver(), getContextRoot()).importOfficialResults()
                .selectResults(PROVIDER, LEADERBOARD);
    }

    /**
     * Waits until a new page load sees the saved score for a competitor whose points changed. The server's live
     * leaderboard cache is refreshed asynchronously, so even the reload triggered by
     * {@link MatchAndApplyScoreCorrectionsDialogPO#applyAll()} may still return a pre-save snapshot. The comparison
     * dialog keeps that snapshot; waiting inside an already open dialog cannot make its local results up-to-date.
     * Cancel stale comparisons and load another page until the changed score becomes visible, then leave that
     * comparison open for the full round-trip assertions. A missing correction fails with a bounded timeout.
     */
    private MatchAndApplyScoreCorrectionsDialogPO openComparisonAfterSavedScoreIsVisible(final String sailId,
            final String raceName, final double expectedTotal) {
        return new WebDriverWait(getWebDriver(), Duration.ofSeconds(PageObject.DEFAULT_WAIT_TIMEOUT_SECONDS))
                .withMessage("Saved score not visible for " + sailId + " / " + raceName + ": " + expectedTotal)
                .until((final WebDriver driver) -> {
                    final MatchAndApplyScoreCorrectionsDialogPO dialog = openComparison();
                    final double total = Double.parseDouble(dialog.getLocalResult(sailId, raceName).split("/", /* limit */ 3)[0]);
                    final boolean isUpToDate = total == expectedTotal;
                    if (!isUpToDate) {
                        dialog.pressCancel();
                    }
                    return isUpToDate ? dialog : null;
                });
    }

    @SeleniumTestCase
    public void testWeightedDisplayAndDiscardedDifferences() {
        final MatchAndApplyScoreCorrectionsDialogPO dialog = openComparison();
        assertAll(
                () -> assertResult(dialog.getLocalResult("GER 1", "M"), /* total */ 10, /* net */ 10, "NONE"),
                () -> assertResult(dialog.getOfficialResult("GER 1", "M"), /* total */ 10, /* net */ 10, "NONE"),
                () -> assertFalse(dialog.isHighlighted("GER 1", "M"), "Equal double-points medal result"),
                () -> assertResult(dialog.getLocalResult("GER 1", "R2"), /* total */ 29, /* net */ 0, "DNF/discarded"),
                () -> assertResult(dialog.getOfficialResult("GER 1", "R2"), /* total */ 29, /* net */ 0, "DNF/discarded"),
                () -> assertFalse(dialog.isHighlighted("GER 1", "R2"), "Equal discarded one-stays-one result"),
                () -> assertResult(dialog.getLocalResult("GER 2", "R2"), /* total */ 25, /* net */ 0, "NONE/discarded"),
                () -> assertResult(dialog.getOfficialResult("GER 2", "R2"), /* total */ 27, /* net */ 0, "NONE/discarded"),
                () -> assertTrue(dialog.isHighlighted("GER 2", "R2"), "Different discarded weighted scores"),
                () -> assertTrue(dialog.isHighlighted("GER 3", "R2"), "DNF versus DNS with equal points"),
                () -> assertTrue(dialog.isHighlighted("GER 4", "R2"), "Different counted scores"),
                () -> assertTrue(dialog.isHighlighted("GER 5", "R1"), "Different discarded ordinary scores"),
                () -> assertEquals(/* expected */ 4, dialog.getHighlightedResultCount(), "Only genuine differences highlighted"));
        dialog.pressCancel();
    }

    @SeleniumTestCase
    public void testApplyingWeightedScoresAndReopening() {
        openComparison().applyAll();
        final MatchAndApplyScoreCorrectionsDialogPO reopened = openComparisonAfterSavedScoreIsVisible("GER 4", "R2",
                /* expectedTotal */ 3);
        assertAll(
                () -> assertResult(reopened.getLocalResult("GER 1", "M"), /* total */ 10, /* net */ 10, "NONE"),
                () -> assertResult(reopened.getLocalResult("GER 1", "R2"), /* total */ 29, /* net */ 0, "DNF/discarded"),
                () -> assertResult(reopened.getLocalResult("GER 2", "R2"), /* total */ 27, /* net */ 0, "NONE/discarded"),
                () -> assertResult(reopened.getLocalResult("GER 3", "R2"), /* total */ 29, /* net */ 0, "DNS/discarded"),
                () -> assertResult(reopened.getLocalResult("GER 4", "R2"), /* total */ 3, /* net */ 3, "NONE"),
                () -> assertResult(reopened.getLocalResult("GER 5", "R1"), /* total */ 16, /* net */ 0, "NONE/discarded"),
                () -> assertEquals(/* expected */ 0, reopened.getHighlightedResultCount(), "All imported results match after saving"));
        reopened.pressCancel();
    }

    private void assertResult(final String text, final double total, final double net, final String reasonAndDiscard) {
        final String[] parts = text.split("/", /* limit */ 3);
        assertEquals(total, Double.parseDouble(parts[0]), text);
        assertEquals(net, Double.parseDouble(parts[1]), text);
        assertEquals(reasonAndDiscard, parts[2], text);
    }
}
