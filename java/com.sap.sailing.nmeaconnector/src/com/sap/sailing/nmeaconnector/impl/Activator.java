package com.sap.sailing.nmeaconnector.impl;

import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;

import com.sap.sailing.nmeaconnector.sentences.AdditionalSentenceParsers;

/**
 * Makes sure the additional NMEA 0183 sentence parsers of the {@code com.sap.sailing.nmeaconnector.sentences} bundle
 * are registered with the Marine API's {@link net.sf.marineapi.nmea.parser.SentenceFactory} before this bundle's
 * wind import reads any sentences. That bundle's own activator registers them, too, but is lazily activated only when
 * one of its classes is loaded, which the {@link AdditionalSentenceParsers#register()} call ensures. Unregistering is
 * left to that bundle, which owns the registrations, so that other users of the parsers are not affected when this
 * bundle stops.
 *
 * @author Axel Uhl (d043530)
 */
public class Activator implements BundleActivator {
    @Override
    public void start(final BundleContext context) throws Exception {
        AdditionalSentenceParsers.register();
    }

    @Override
    public void stop(final BundleContext context) throws Exception {
    }
}
