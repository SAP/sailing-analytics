package com.sap.sailing.nmeaconnector.sentences.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sap.sailing.nmeaconnector.sentences.BATSentence;
import com.sap.sailing.nmeaconnector.sentences.AdditionalSentenceParsers;
import com.sap.sailing.nmeaconnector.sentences.WindBotBATSentence;
import com.sap.sailing.nmeaconnector.sentences.impl.BATParser;
import com.sap.sailing.nmeaconnector.sentences.impl.WindBotBATParser;

import net.sf.marineapi.nmea.event.AbstractSentenceListener;
import net.sf.marineapi.nmea.io.SentenceReader;
import net.sf.marineapi.nmea.parser.SentenceFactory;
import net.sf.marineapi.nmea.sentence.Sentence;

/**
 * Tests the {@link WindBotBATParser} for the battery status sentence that WindBot devices send in their NMEA 0183
 * "Pig Tail" output, using examples from and the full content of the two recordings
 * {@code resources/00000155.nmea.nma} and {@code resources/000004cd.nmea.nma}. In particular, it verifies that WindBot
 * {@code $INBAT} sentences and SailTimer {@code $WIBAT} sentences end up with their respective parsers although they
 * share the same sentence type.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class WindBotBATTest {
    private static final String EXAMPLE_155 = "$INBAT,4.16,-414,3.3,4.1,100,,*49";
    private static final String EXAMPLE_4CD = "$INBAT,4.15,-2014,3.3,4.1,100,DC,*7B";

    @BeforeEach
    public void setUp() {
        AdditionalSentenceParsers.register();
    }

    @AfterEach
    public void tearDown() {
        AdditionalSentenceParsers.unregister();
    }

    @Test
    public void testParsingExamples() {
        final WindBotBATSentence bat155 = new WindBotBATParser(EXAMPLE_155);
        assertEquals(WindBotBATSentence.TALKER_ID, bat155.getTalkerId());
        assertEquals(WindBotBATSentence.SENTENCE_ID, bat155.getSentenceId());
        assertEquals(/* expected */ 7, bat155.getFieldCount());
        assertEquals(/* expected */ 4.16, bat155.getVoltage(), /* delta */ 0.000001);
        assertEquals(/* expected */ -414, bat155.getCurrentInMilliamperes(), /* delta */ 0.000001);
        assertEquals(/* expected */ 3.3, bat155.getEmptyVoltage(), /* delta */ 0.000001);
        assertEquals(/* expected */ 4.1, bat155.getFullVoltage(), /* delta */ 0.000001);
        assertEquals(/* expected */ 100, bat155.getStateOfChargeInPercent());
        assertNull(bat155.getIndicator());
        final WindBotBATSentence bat4cd = new WindBotBATParser(EXAMPLE_4CD);
        assertEquals(/* expected */ -2014, bat4cd.getCurrentInMilliamperes(), /* delta */ 0.000001);
        assertEquals("DC", bat4cd.getIndicator());
    }

    @Test
    public void testFactoryDistinguishesWindBotFromSailTimerBAT() {
        final Sentence windBot = SentenceFactory.getInstance().createParser(EXAMPLE_155);
        assertTrue(windBot instanceof WindBotBATParser);
        final Sentence sailTimer = SentenceFactory.getInstance().createParser(BATTest.EXAMPLE);
        assertTrue(sailTimer instanceof BATParser);
        assertEquals(/* expected */ 5, ((BATSentence) sailTimer).getBaseUnitBatteryLevel());
    }

    @Test
    public void testCreatingSentencesReproducesExamples() {
        final WindBotBATSentence bat155 = new WindBotBATParser(WindBotBATSentence.TALKER_ID);
        bat155.setVoltage(4.16);
        bat155.setCurrentInMilliamperes(-414);
        bat155.setEmptyVoltage(3.3);
        bat155.setFullVoltage(4.1);
        bat155.setStateOfChargeInPercent(100);
        assertEquals(EXAMPLE_155, bat155.toSentence());
        final WindBotBATSentence bat4cd = new WindBotBATParser(EXAMPLE_155);
        bat4cd.setVoltage(4.15);
        bat4cd.setCurrentInMilliamperes(-2014);
        bat4cd.setIndicator("DC");
        assertEquals(EXAMPLE_4CD, bat4cd.toSentence());
    }

    @Test
    public void testReadingRecordings() throws IOException, InterruptedException {
        assertRecording("resources/00000155.nmea.nma", /* expectedNumberOfBATSentences */ 2117, /* expectedIndicator */ null);
        assertRecording("resources/000004cd.nmea.nma", /* expectedNumberOfBATSentences */ 1486, /* expectedIndicator */ "DC");
    }

    /**
     * Reads all sentences from the recording and checks that all {@code $INBAT} sentences are delivered as
     * {@link WindBotBATSentence}s and none as SailTimer {@link BATSentence}, and that their content matches the
     * interpretation documented in {@link WindBotBATSentence}: the battery discharges, and the state of charge
     * corresponds to the voltage interpolated linearly between the "empty" and the "full" voltage, capped at 100%.
     */
    private void assertRecording(final String fileName, final int expectedNumberOfBATSentences, final String expectedIndicator)
            throws IOException, InterruptedException {
        final List<WindBotBATSentence> windBotBATs = new ArrayList<>();
        final List<BATSentence> sailTimerBATs = new ArrayList<>();
        try (final InputStream inputStream = new FileInputStream(fileName)) {
            final CountDownLatch finishedLatch = new CountDownLatch(1);
            final SentenceReader reader = new SentenceReader(inputStream);
            reader.addSentenceListener(new AbstractSentenceListener<WindBotBATSentence>() {
                @Override
                public void sentenceRead(final WindBotBATSentence sentence) {
                    windBotBATs.add(sentence);
                }

                @Override
                public void readingStopped() {
                    finishedLatch.countDown();
                }
            });
            reader.addSentenceListener(new AbstractSentenceListener<BATSentence>() {
                @Override
                public void sentenceRead(final BATSentence sentence) {
                    sailTimerBATs.add(sentence);
                }
            });
            reader.start();
            finishedLatch.await();
        }
        assertEquals(expectedNumberOfBATSentences, windBotBATs.size());
        assertTrue(sailTimerBATs.isEmpty());
        for (final WindBotBATSentence bat : windBotBATs) {
            assertTrue(bat.getCurrentInMilliamperes() < 0, "Expected battery to discharge in " + bat);
            final double linearStateOfCharge = Math.min(100.0,
                    100.0 * (bat.getVoltage() - bat.getEmptyVoltage()) / (bat.getFullVoltage() - bat.getEmptyVoltage()));
            assertEquals(linearStateOfCharge, bat.getStateOfChargeInPercent(), /* delta */ 1.51, bat.toString());
            assertEquals(expectedIndicator, bat.getIndicator());
        }
    }
}
