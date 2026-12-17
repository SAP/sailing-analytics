package com.sap.sailing.selenium.pages.leaderboardedit;

import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.Select;

import com.sap.sailing.selenium.pages.common.DataEntryDialogPO;

/** Selects a provider and its published result before opening the actual race/competitor matching dialog. */
public class ResultSelectionAndApplyDialogPO extends DataEntryDialogPO {
    public ResultSelectionAndApplyDialogPO(final WebDriver driver, final WebElement element) {
        super(driver, element);
    }

    public MatchAndApplyScoreCorrectionsDialogPO selectResults(final String provider, final String eventName) {
        final WebElement providers = findElementBySeleniumId("ScoreCorrectionProviderListBox");
        waitUntil(providers::isEnabled);
        new Select(providers).selectByVisibleText(provider);
        final WebElement results = findElementBySeleniumId("ScoreCorrectionResultsListBox");
        waitUntil(() -> results.isDisplayed() && providers.isEnabled()
                && new Select(results).getOptions().stream().anyMatch(option -> option.getText().startsWith(eventName + ",")));
        final String resultLabel = new Select(results).getOptions().stream()
                .map(WebElement::getText).filter(text -> text.startsWith(eventName + ",")).findFirst().get();
        new Select(results).selectByVisibleText(resultLabel);
        clickOkButtonOrThrow();
        waitForElementBySeleniumId(driver, "MatchAndApplyScoreCorrectionsDialog", DEFAULT_WAIT_TIMEOUT_SECONDS);
        return new MatchAndApplyScoreCorrectionsDialogPO(driver,
                findElementBySeleniumId(driver, "MatchAndApplyScoreCorrectionsDialog"));
    }
}
