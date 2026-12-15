package com.sap.sailing.nmeaconnector.sentences;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;

import com.sap.sailing.nmeaconnector.sentences.impl.AAMParser;
import com.sap.sailing.nmeaconnector.sentences.impl.BATParser;
import com.sap.sailing.nmeaconnector.sentences.impl.BWCParser;
import com.sap.sailing.nmeaconnector.sentences.impl.BWRParser;
import com.sap.sailing.nmeaconnector.sentences.impl.GLCParser;
import com.sap.sailing.nmeaconnector.sentences.impl.PILOTParser;
import com.sap.sailing.nmeaconnector.sentences.impl.WindBotBATParser;

import net.sf.marineapi.nmea.parser.SentenceFactory;
import net.sf.marineapi.nmea.parser.SentenceParser;
import net.sf.marineapi.nmea.sentence.TalkerId;

/**
 * Registers the NMEA 0183 sentence parsers of this bundle with the Marine API's {@link SentenceFactory}
 * {@link SentenceFactory#getInstance() default instance}, and unregisters them again. The Marine API only knows the
 * standard NMEA 0183 sentences; a {@link net.sf.marineapi.nmea.io.SentenceReader} reading a sentence for which no
 * parser has been registered logs an exception and skips the sentence. The parsers registered here cover sentences that are proprietary or
 * otherwise not supported by the Marine API:
 * <ul>
 * <li>{@link AAMSentence}, {@link BWCSentence}, {@link BWRSentence} and {@link GLCSentence}, registered by sentence
 * type, i.e., for all talker IDs;</li>
 * <li>the SailTimer wind vane's {@link BATSentence}, registered for sentence type {@code BAT} and all talker IDs;</li>
 * <li>the WindBot "Pig Tail" header sentence {@link PILOTSentence}, registered for the proprietary sentence ID
 * {@link PILOTSentence#SENTENCE_ID};</li>
 * <li>the WindBot battery status {@link WindBotBATSentence}, registered for talker ID
 * {@link WindBotBATSentence#TALKER_ID} and sentence type {@code BAT} only, using
 * {@link SentenceFactory#registerParser(TalkerId, String, Class)}, so that it takes precedence over the SailTimer
 * {@link BATSentence} parser for {@code $INBAT} sentences while {@code $WIBAT} and other talkers' {@code BAT}
 * sentences still go to the latter.</li>
 * </ul>
 * In an OSGi environment, this bundle's activator calls {@link #register()} when the bundle starts and
 * {@link #unregister()} when it stops. Code that may run without OSGi, e.g., tests, can call {@link #register()}
 * itself; calling it more than once does no harm.
 * <p>
 *
 * Registration never replaces a parser that has already been registered for the same sentence type or the same
 * combination of talker ID and sentence type, e.g., by an application that brings its own parser. Accordingly,
 * {@link #unregister()} only removes registrations of this bundle's parser classes, leaving registrations of other
 * classes intact.
 *
 * @author Axel Uhl
 */
public class AdditionalSentenceParsers {
    /**
     * Parsers registered by sentence type, regardless of the talker ID; for proprietary sentences, the sentence type is
     * everything after the {@code $P} prefix up to the first comma, such as {@link PILOTSentence#SENTENCE_ID}
     */
    private static final Map<String, Class<? extends SentenceParser>> parsersBySentenceType;

    /**
     * Parsers that apply only to sentences of a specific talker, keyed by talker ID and then by sentence type; see
     * {@link SentenceFactory#registerParser(TalkerId, String, Class)}
     */
    private static final Map<TalkerId, Map<String, Class<? extends SentenceParser>>> talkerSpecificParsers;

    static {
        final Map<String, Class<? extends SentenceParser>> bySentenceType = new HashMap<>();
        bySentenceType.put("BAT", BATParser.class);
        bySentenceType.put("AAM", AAMParser.class);
        bySentenceType.put("GLC", GLCParser.class);
        bySentenceType.put("BWC", BWCParser.class);
        bySentenceType.put("BWR", BWRParser.class);
        bySentenceType.put(PILOTSentence.SENTENCE_ID, PILOTParser.class);
        parsersBySentenceType = Collections.unmodifiableMap(bySentenceType);
        final Map<TalkerId, Map<String, Class<? extends SentenceParser>>> byTalker = new HashMap<>();
        byTalker.put(WindBotBATSentence.TALKER_ID,
                Collections.singletonMap(WindBotBATSentence.SENTENCE_ID, WindBotBATParser.class));
        talkerSpecificParsers = Collections.unmodifiableMap(byTalker);
    }

    private AdditionalSentenceParsers() {
    }

    /**
     * Registers this bundle's parsers with the {@link SentenceFactory#getInstance() default sentence factory}, unless
     * a parser has already been registered for the respective sentence type or combination of talker ID and sentence
     * type.
     */
    public static void register() {
        final SentenceFactory sentenceFactory = SentenceFactory.getInstance();
        for (final Entry<String, Class<? extends SentenceParser>> e : parsersBySentenceType.entrySet()) {
            if (!sentenceFactory.hasParser(e.getKey())) {
                sentenceFactory.registerParser(e.getKey(), e.getValue());
            }
        }
        for (final Entry<TalkerId, Map<String, Class<? extends SentenceParser>>> talkerAndParsers : talkerSpecificParsers.entrySet()) {
            for (final Entry<String, Class<? extends SentenceParser>> e : talkerAndParsers.getValue().entrySet()) {
                if (!sentenceFactory.hasParser(talkerAndParsers.getKey(), e.getKey())) {
                    sentenceFactory.registerParser(talkerAndParsers.getKey(), e.getKey(), e.getValue());
                }
            }
        }
    }

    /**
     * Removes all registrations of this bundle's parser classes from the {@link SentenceFactory#getInstance() default
     * sentence factory}. {@link SentenceFactory#unregisterParser(Class)} only removes registrations of the class
     * passed, so registrations of other classes for the same sentence types remain intact.
     */
    public static void unregister() {
        final SentenceFactory sentenceFactory = SentenceFactory.getInstance();
        for (final Class<? extends SentenceParser> parserClass : parsersBySentenceType.values()) {
            sentenceFactory.unregisterParser(parserClass);
        }
        for (final Map<String, Class<? extends SentenceParser>> parsers : talkerSpecificParsers.values()) {
            for (final Class<? extends SentenceParser> parserClass : parsers.values()) {
                sentenceFactory.unregisterParser(parserClass);
            }
        }
    }
}
