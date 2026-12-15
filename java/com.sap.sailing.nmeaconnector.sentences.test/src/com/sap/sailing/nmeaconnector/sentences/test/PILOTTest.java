package com.sap.sailing.nmeaconnector.sentences.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

import com.sap.sailing.nmeaconnector.sentences.AdditionalSentenceParsers;
import com.sap.sailing.nmeaconnector.sentences.PILOTSentence;
import com.sap.sailing.nmeaconnector.sentences.impl.PILOTParser;

import net.sf.marineapi.nmea.event.AbstractSentenceListener;
import net.sf.marineapi.nmea.io.SentenceReader;
import net.sf.marineapi.nmea.parser.DataNotAvailableException;
import net.sf.marineapi.nmea.parser.SentenceFactory;
import net.sf.marineapi.nmea.sentence.TalkerId;

/**
 * Tests the {@link PILOTParser} for the header sentence that WindBot devices send once at the start of their NMEA 0183
 * "Pig Tail" output, using the examples found in the two recordings {@code resources/00000155.nmea.nma} and
 * {@code resources/000004cd.nmea.nma}.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class PILOTTest {
    private static final String EXAMPLE_155 = "$PILOT,0,00-00-00T00:00:00.000Z,DC-NK-AAEJ,0x155*1A";
    private static final String EXAMPLE_4CD = "$PILOT,0,00-00-00T00:00:00.000Z,DC-MM-AAAK,0x4cd*18";

    @BeforeEach
    public void setUp() {
        AdditionalSentenceParsers.register();
    }

    @AfterEach
    public void tearDown() {
        AdditionalSentenceParsers.unregister();
    }

    @Test
    public void testParsingExample() {
        final PILOTSentence pilot = new PILOTParser(EXAMPLE_155);
        assertEquals(TalkerId.P, pilot.getTalkerId());
        assertEquals(PILOTSentence.SENTENCE_ID, pilot.getSentenceId());
        assertTrue(pilot.isProprietary());
        assertEquals(/* expected */ 4, pilot.getFieldCount());
        assertEquals("0", pilot.getUnidentifiedFirstField());
        assertEquals("00-00-00T00:00:00.000Z", pilot.getTimeStampString());
        assertFalse(pilot.hasValidTimeStamp());
        assertThrows(DataNotAvailableException.class, pilot::getTimeStampInMillisecondsSinceEpoch);
        assertEquals("DC-NK-AAEJ", pilot.getDeviceSerialNumber());
        assertEquals(/* expected */ 0x155, pilot.getHexIdentifier());
    }

    @Test
    public void testFactoryCreatesPILOTParser() {
        final PILOTSentence pilot = (PILOTSentence) SentenceFactory.getInstance().createParser(EXAMPLE_4CD);
        assertEquals("DC-MM-AAAK", pilot.getDeviceSerialNumber());
        assertEquals(/* expected */ 0x4cd, pilot.getHexIdentifier());
    }

    @Test
    public void testCreatingSentence() {
        final PILOTSentence pilot = new PILOTParser(TalkerId.P);
        pilot.setUnidentifiedFirstField("0");
        pilot.setTimeStampInMillisecondsSinceEpoch(1718112240000l);
        pilot.setDeviceSerialNumber("DC-MM-AAAK");
        pilot.setHexIdentifier(0x4cd);
        final PILOTSentence parsed = new PILOTParser(pilot.toSentence());
        assertTrue(pilot.toSentence().startsWith("$PILOT,0,2024-06-11T13:24:00.000Z,DC-MM-AAAK,0x4cd*"));
        assertTrue(parsed.hasValidTimeStamp());
        assertEquals(/* expected */ 1718112240000l, parsed.getTimeStampInMillisecondsSinceEpoch());
        assertEquals("DC-MM-AAAK", parsed.getDeviceSerialNumber());
        assertEquals(/* expected */ 0x4cd, parsed.getHexIdentifier());
    }

    @Test
    public void testReadingRecordings() throws IOException, InterruptedException {
        final List<PILOTSentence> pilots155 = readPILOTSentences("resources/00000155.nmea.nma");
        assertEquals(/* expected */ 1, pilots155.size());
        assertEquals("DC-NK-AAEJ", pilots155.get(0).getDeviceSerialNumber());
        final List<PILOTSentence> pilots4cd = readPILOTSentences("resources/000004cd.nmea.nma");
        assertEquals(/* expected */ 1, pilots4cd.size());
        assertEquals("DC-MM-AAAK", pilots4cd.get(0).getDeviceSerialNumber());
    }

    private List<PILOTSentence> readPILOTSentences(final String fileName) throws IOException, InterruptedException {
        final List<PILOTSentence> result = new ArrayList<>();
        try (final InputStream inputStream = new FileInputStream(fileName)) {
            final CountDownLatch finishedLatch = new CountDownLatch(1);
            final SentenceReader reader = new SentenceReader(inputStream);
            reader.addSentenceListener(new AbstractSentenceListener<PILOTSentence>() {
                @Override
                public void sentenceRead(final PILOTSentence sentence) {
                    result.add(sentence);
                }

                @Override
                public void readingStopped() {
                    finishedLatch.countDown();
                }
            });
            reader.start();
            finishedLatch.await();
        }
        return result;
    }
}
