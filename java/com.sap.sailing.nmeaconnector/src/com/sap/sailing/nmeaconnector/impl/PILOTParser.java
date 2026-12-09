package com.sap.sailing.nmeaconnector.impl;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

import com.sap.sailing.nmeaconnector.PILOTSentence;
import com.sap.sse.common.TimePoint;
import com.sap.sse.common.impl.MillisecondsTimePoint;

import net.sf.marineapi.nmea.parser.SentenceParser;
import net.sf.marineapi.nmea.sentence.TalkerId;

/**
 * Parser for the WindBot "Pig Tail" header sentence described in {@link PILOTSentence}. It is registered with the
 * Marine API's {@link net.sf.marineapi.nmea.parser.SentenceFactory} under {@link PILOTSentence#SENTENCE_ID} by
 * {@link NmeaUtilImpl#registerAdditionalParsers()}.
 *
 * @author Axel Uhl
 */
public class PILOTParser extends SentenceParser implements PILOTSentence {
    private static final int UNIDENTIFIED_FIRST_FIELD = 0;
    private static final int TIME_STAMP = 1;
    private static final int DEVICE_SERIAL_NUMBER = 2;
    private static final int HEX_IDENTIFIER = 3;
    private static final int FIELD_COUNT = 4;
    private static final String HEX_PREFIX = "0x";
    private static final DateTimeFormatter TIME_STAMP_FORMATTER = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    /**
     * Creates a new instance of PILOTParser.
     *
     * @param nmea
     *            PILOT sentence String, e.g., {@code "$PILOT,0,00-00-00T00:00:00.000Z,DC-NK-AAEJ,0x155*1A"}
     */
    public PILOTParser(final String nmea) {
        super(nmea, SENTENCE_ID);
    }

    /**
     * Creates a new empty PILOT sentence. The {@code talker} is expected to be {@link TalkerId#P} because the
     * sentence is proprietary; any other talker ID would not produce a {@code $PILOT} sentence.
     *
     * @param talker
     *            Talker ID to set
     */
    public PILOTParser(final TalkerId talker) {
        super(talker, SENTENCE_ID, FIELD_COUNT);
    }

    @Override
    public String getUnidentifiedFirstField() {
        return getStringValue(UNIDENTIFIED_FIRST_FIELD);
    }

    @Override
    public void setUnidentifiedFirstField(final String value) {
        setStringValue(UNIDENTIFIED_FIRST_FIELD, value);
    }

    @Override
    public String getTimeStampString() {
        return getStringValue(TIME_STAMP);
    }

    @Override
    public TimePoint getTimePoint() {
        TimePoint result;
        if (hasValue(TIME_STAMP)) {
            try {
                result = new MillisecondsTimePoint(Instant.parse(getTimeStampString()).toEpochMilli());
            } catch (DateTimeParseException e) {
                // e.g., the all-zeros placeholder sent while the device has no valid time yet
                result = null;
            }
        } else {
            result = null;
        }
        return result;
    }

    @Override
    public void setTimePoint(final TimePoint timePoint) {
        setStringValue(TIME_STAMP, TIME_STAMP_FORMATTER.format(Instant.ofEpochMilli(timePoint.asMillis())));
    }

    @Override
    public String getDeviceSerialNumber() {
        return getStringValue(DEVICE_SERIAL_NUMBER);
    }

    @Override
    public void setDeviceSerialNumber(final String deviceSerialNumber) {
        setStringValue(DEVICE_SERIAL_NUMBER, deviceSerialNumber);
    }

    @Override
    public long getHexIdentifier() {
        final String value = getStringValue(HEX_IDENTIFIER);
        final String digits = value.regionMatches(/* ignoreCase */ true, /* toffset */ 0, HEX_PREFIX, /* ooffset */ 0, HEX_PREFIX.length())
                ? value.substring(HEX_PREFIX.length()) : value;
        return Long.parseLong(digits, /* radix */ 16);
    }

    @Override
    public void setHexIdentifier(final long hexIdentifier) {
        setStringValue(HEX_IDENTIFIER, HEX_PREFIX + Long.toHexString(hexIdentifier));
    }
}
