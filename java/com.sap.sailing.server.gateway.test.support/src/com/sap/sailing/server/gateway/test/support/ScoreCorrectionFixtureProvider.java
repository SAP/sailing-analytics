package com.sap.sailing.server.gateway.test.support;

import java.util.Collections;

import com.sap.sailing.resultimport.impl.ResultDocumentDescriptorImpl;
import com.sap.sailing.xrr.resultimport.ParserFactory;
import com.sap.sailing.xrr.resultimport.impl.ScoreCorrectionProviderImpl;

/**
 * Exposes a bundled XRR document through the production {@link ScoreCorrectionProviderImpl}. Only the document
 * source and provider name differ from the regular file-based importer: enumeration, XML parsing, RPC conversion
 * and the browser's result selection all use production code. A distinct name keeps this fixture separate from
 * any results in the server's configured XRR import directory.
 */
public class ScoreCorrectionFixtureProvider extends ScoreCorrectionProviderImpl {
    private static final long serialVersionUID = 1889046040329433895L;

    public ScoreCorrectionFixtureProvider() {
        super(() -> Collections.singleton(new ResultDocumentDescriptorImpl(
                ScoreCorrectionFixtureProvider.class.getResourceAsStream("/score-correction-results.xml"),
                "score-correction-results.xml", /* lastModified */ null)), ParserFactory.INSTANCE);
    }

    @Override
    public String getName() {
        return "Selenium XRR score correction fixture";
    }
}
