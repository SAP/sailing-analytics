package com.sap.sailing.nmeaconnector.sentences;

import net.sf.marineapi.nmea.sentence.Sentence;
import net.sf.marineapi.nmea.sentence.TalkerId;

/**
 * Header sentence that WindBot devices emit once at the beginning of the NMEA 0183 stream on their external "Pig Tail"
 * connector, before any of the regular sentences such as GGA, MWV, MWD, HDG, VTG, ZDA or the WindBot-specific BAT
 * sentence. Two recordings starting with such a sentence can be found in the
 * {@code com.sap.sailing.nmeaconnector.sentences.test} fragment's {@code resources} folder ({@code 00000155.nmea.nma}
 * and {@code 000004cd.nmea.nma}). Example:
 *
 * <pre>
 * $PILOT,0,00-00-00T00:00:00.000Z,DC-NK-AAEJ,0x155*1A
 *
 * 1) a field whose meaning is not yet known; "0" in all recordings seen so far
 * 2) a time stamp in ISO 8601 format; all digits are zero when the device has no valid time yet, e.g., right
 *    after power-up before the first GPS fix
 * 3) the device serial number, in the same "DC-XX-XXXX" format that the Igtimi / Riot Protobuf stream uses
 *    to identify the device
 * 4) a hexadecimal number with "0x" prefix; in the recordings it matches the recording's file name, e.g.,
 *    0x155 for 00000155.nmea.nma
 * 5) Checksum
 * </pre>
 *
 * The sentence is particularly useful when converting a WindBot NMEA stream into a Riot-compatible Protobuf stream
 * because none of the other sentences identifies the device. Note, however, that it appears only once per
 * transmission; a consumer that starts listening in the middle of a stream will not see it and needs to obtain the
 * device serial number from elsewhere.
 * <p>
 *
 * The leading {@code $P} marks a proprietary sentence in NMEA 0183. The {@link TalkerId} therefore is
 * {@link TalkerId#P}, and the remaining characters up to the first comma, {@code "ILOT"}, form the
 * {@link #getSentenceId() sentence ID} under which {@link AdditionalSentenceParsers#register()} registers the
 * {@link com.sap.sailing.nmeaconnector.sentences.impl.PILOTParser}. This is in contrast to standard sentences such as
 * {@code $INGGA} where the two characters following the {@code $} form the talker ID ({@code IN}) and the next three
 * the sentence ID ({@code GGA}).
 *
 * @author Axel Uhl
 */
public interface PILOTSentence extends Sentence {
    /**
     * The sentence ID as determined by the Marine API for proprietary sentences, which is everything after the
     * {@code $P} prefix up to the first comma.
     */
    String SENTENCE_ID = "ILOT";

    /**
     * @return the raw content of the first field whose meaning has not yet been understood; "0" in all recordings seen
     *         so far
     */
    String getUnidentifiedFirstField();

    void setUnidentifiedFirstField(String value);

    /**
     * @return the raw time stamp string as transmitted, e.g., {@code "00-00-00T00:00:00.000Z"}
     */
    String getTimeStampString();

    /**
     * Tells whether the time stamp field contains a valid ISO 8601 time stamp that
     * {@link #getTimeStampInMillisecondsSinceEpoch()} can convert. WindBots send the all-zeros placeholder
     * {@code "00-00-00T00:00:00.000Z"} while they have no valid time yet, e.g., right after power-up before the first
     * GPS fix; for such a placeholder, this method returns {@code false}.
     */
    boolean hasValidTimeStamp();

    /**
     * Returns the time stamp as the number of milliseconds since the epoch, i.e., since 1970-01-01T00:00:00Z (UTC),
     * not counting leap seconds. This is the same representation as used by {@link System#currentTimeMillis()},
     * {@link java.time.Instant#toEpochMilli()} and {@link java.util.Date#getTime()}, and by the {@code uint64}
     * {@code timestamp} fields of the Igtimi Riot Protobuf messages into which WindBot data may be converted. It
     * therefore converts directly into those types, e.g., using {@link java.time.Instant#ofEpochMilli(long)}, or into
     * a {@code com.sap.sse.common.TimePoint} using {@code TimePoint.of(long)}, without this bundle depending on any
     * such type.
     *
     * @return the time stamp in milliseconds since the epoch
     * @throws net.sf.marineapi.nmea.parser.DataNotAvailableException
     *             if the field is empty or does not contain a valid ISO 8601 time stamp, such as the all-zeros
     *             placeholder; use {@link #hasValidTimeStamp()} to check before calling this method
     */
    long getTimeStampInMillisecondsSinceEpoch();

    /**
     * Sets the time stamp field to the ISO 8601 representation, in UTC and with millisecond precision, of the time
     * point given as milliseconds since the epoch (see {@link #getTimeStampInMillisecondsSinceEpoch()}), e.g.,
     * {@code "2024-06-11T13:24:00.000Z"} for {@code 1718112240000}.
     */
    void setTimeStampInMillisecondsSinceEpoch(long timeStampInMillisecondsSinceEpoch);

    /**
     * @return the device serial number, e.g., {@code "DC-NK-AAEJ"}
     * @throws net.sf.marineapi.nmea.parser.DataNotAvailableException
     *             if the field is empty
     */
    String getDeviceSerialNumber();

    void setDeviceSerialNumber(String deviceSerialNumber);

    /**
     * @return the value of the hexadecimal fourth field, e.g., 0x155 for {@code "0x155"}
     * @throws net.sf.marineapi.nmea.parser.DataNotAvailableException
     *             if the field is empty
     */
    long getHexIdentifier();

    /**
     * Sets the fourth field to the hexadecimal representation of {@code hexIdentifier}, using lower-case digits and the
     * {@code "0x"} prefix, as observed in the recordings, e.g., {@code "0x4cd"}
     */
    void setHexIdentifier(long hexIdentifier);
}
