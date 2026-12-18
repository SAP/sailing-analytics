package com.sap.sailing.nmeaconnector.sentences.impl;

import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;

import com.sap.sailing.nmeaconnector.sentences.AdditionalSentenceParsers;

/**
 * Registers this bundle's NMEA 0183 sentence parsers with the Marine API's
 * {@link net.sf.marineapi.nmea.parser.SentenceFactory} when the bundle starts, and unregisters them when it stops; see
 * {@link AdditionalSentenceParsers}.
 *
 * @author Axel Uhl
 */
public class Activator implements BundleActivator {
    @Override
    public void start(final BundleContext context) throws Exception {
        AdditionalSentenceParsers.register();
    }

    @Override
    public void stop(final BundleContext context) throws Exception {
        AdditionalSentenceParsers.unregister();
    }
}
