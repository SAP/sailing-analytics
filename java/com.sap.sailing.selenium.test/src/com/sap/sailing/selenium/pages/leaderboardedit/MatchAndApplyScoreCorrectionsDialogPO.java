package com.sap.sailing.selenium.pages.leaderboardedit;

import java.util.List;

import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.Select;

import com.sap.sailing.selenium.pages.common.DataEntryDialogPO;

/**
 * Reads the rendered local and official results in the import dialog. Cells are located by the selected official
 * sail identifier and the local race name, so the assertions are independent of competitor ranking and row order.
 * Inspecting the actual bold markup catches regressions in the dialog's wiring as well as in its comparison logic.
 */
public class MatchAndApplyScoreCorrectionsDialogPO extends DataEntryDialogPO {
    public MatchAndApplyScoreCorrectionsDialogPO(final WebDriver driver, final WebElement element) {
        super(driver, element);
    }

    private WebElement getCell(final String sailId, final String raceName) {
        final List<WebElement> rows = findElementBySeleniumId("ScoreCorrectionsGrid").findElements(By.xpath("./tbody/tr"));
        final List<WebElement> headers = rows.get(/* index */ 0).findElements(By.xpath("./td"));
        int column = -1;
        for (int i = 1; i < headers.size(); i++) {
            if (raceName.equals(headers.get(i).findElement(By.className("gwt-Label")).getText())) {
                column = i;
            }
        }
        WebElement result = null;
        for (final WebElement row : rows.subList(/* fromIndex */ 1, rows.size())) {
            final List<WebElement> cells = row.findElements(By.xpath("./td"));
            if (sailId.equals(new Select(cells.get(/* index */ 0).findElement(By.tagName("select")))
                    .getFirstSelectedOption().getText()) && column >= 0) {
                result = cells.get(column);
            }
        }
        if (result == null) {
            throw new IllegalArgumentException("No matched result for " + sailId + " / " + raceName);
        }
        return result;
    }

    public String getLocalResult(final String sailId, final String raceName) {
        return getCell(sailId, raceName).findElement(By.className("gwt-Label")).getText();
    }

    public String getOfficialResult(final String sailId, final String raceName) {
        return getCell(sailId, raceName).findElement(By.className("gwt-HTML")).getText();
    }

    public boolean isHighlighted(final String sailId, final String raceName) {
        return !getCell(sailId, raceName).findElements(By.cssSelector(".gwt-HTML b")).isEmpty();
    }

    public int getHighlightedResultCount() {
        return findElementBySeleniumId("ScoreCorrectionsGrid").findElements(By.cssSelector(".gwt-HTML b")).size();
    }

    public void applyAll() {
        setCheckboxSelected(() -> findElementBySeleniumId("SelectAllScoreCorrectionsCheckBox")
                .findElement(By.tagName("input")), /* selected */ true);
        final int completedLoads = getNumberOfFinishedAjaxRequests("loadLeaderboardData");
        clickOkButtonOrThrow();
        waitForElementNotExistsBySeleniumId(driver, "MatchAndApplyScoreCorrectionsDialog");
        // The unmarked save RPC reloads the leaderboard only from its success callback.
        waitForAjaxRequestsExecuted("loadLeaderboardData", completedLoads + 1);
    }
}
