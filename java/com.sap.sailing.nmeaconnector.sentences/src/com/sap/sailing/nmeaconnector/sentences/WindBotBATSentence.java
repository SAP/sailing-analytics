package com.sap.sailing.nmeaconnector.sentences;

import net.sf.marineapi.nmea.sentence.Sentence;
import net.sf.marineapi.nmea.sentence.TalkerId;

/**
 * Battery status sentence that WindBot devices emit every few seconds in the NMEA 0183 stream on their
 * external "Pig Tail" connector, using the talker ID {@link TalkerId#IN IN} (integrated instrumentation). Examples
 * from the recordings {@code 00000155.nmea.nma} and {@code 000004cd.nmea.nma} in the
 * {@code com.sap.sailing.nmeaconnector.sentences.test} fragment's {@code resources} folder:
 *
 * <pre>
 * $INBAT,4.16,-414,3.3,4.1,100,,*49
 * $INBAT,4.15,-2014,3.3,4.1,100,DC,*7B
 *
 * 1) battery voltage in volts
 * 2) battery current in milliamperes; negative while the battery is discharging
 * 3) the battery voltage considered "empty" (0% state of charge), in volts
 * 4) the battery voltage considered "full" (100% state of charge), in volts
 * 5) the battery state of charge in percent
 * 6) an indicator of unknown meaning; either empty or "DC"
 * 7) a field of unknown meaning; empty in all recordings seen so far
 * 8) Checksum
 * </pre>
 *
 * No specification of this sentence is available; the meaning of the fields was inferred from the recordings. In
 * both recordings, the current is negative throughout while the voltage and the state of charge decrease, and the
 * state of charge equals the voltage interpolated linearly between the "empty" and the "full" voltage, capped at 100%,
 * within 1.5 percentage points. The "DC" indicator was present throughout one recording and absent throughout the
 * other; since the battery discharged in both cases, it does not seem to indicate charging.
 * <p>
 *
 * {@code BAT} is not a standard NMEA 0183 sentence, and the SailTimer wind vane uses the same sentence type with an
 * entirely different format, see {@link BATSentence}. The two are told apart by their talker IDs: the
 * {@link com.sap.sailing.nmeaconnector.sentences.impl.WindBotBATParser} is registered for the combination of talker ID
 * {@link TalkerId#IN IN} and sentence type {@code BAT} only, using
 * {@link net.sf.marineapi.nmea.parser.SentenceFactory#registerParser(TalkerId, String, Class)}, whereas the
 * {@link com.sap.sailing.nmeaconnector.sentences.impl.BATParser} remains registered for {@code BAT} sentences of all other
 * talkers, such as {@code $WIBAT}.
 * <p>
 *
 * The state of charge maps to the battery level that Riot devices report as a {@code Number} data point in their
 * Protobuf stream, see {@code com.sap.sailing.domain.igtimiadapter.datatypes.BatteryLevel}. Note that the sentence
 * carries no time stamp; a time point has to be taken from surrounding sentences such as GGA and ZDA.
 *
 * @author Axel Uhl
 */
public interface WindBotBATSentence extends Sentence {
    /**
     * The talker ID that WindBots use for this sentence, and for which the
     * {@link com.sap.sailing.nmeaconnector.sentences.impl.WindBotBATParser} is registered
     */
    TalkerId TALKER_ID = TalkerId.IN;

    String SENTENCE_ID = "BAT";

    /**
     * @return the battery voltage in volts, e.g., 4.16
     */
    double getVoltage();

    void setVoltage(double voltage);

    /**
     * @return the battery current in milliamperes, negative while the battery is discharging, e.g., -414
     */
    double getCurrentInMilliamperes();

    void setCurrentInMilliamperes(double currentInMilliamperes);

    /**
     * @return the battery voltage in volts that corresponds to a 0% {@link #getStateOfChargeInPercent() state of
     *         charge}, e.g., 3.3
     */
    double getEmptyVoltage();

    void setEmptyVoltage(double emptyVoltage);

    /**
     * @return the battery voltage in volts that corresponds to a 100% {@link #getStateOfChargeInPercent() state of
     *         charge}, e.g., 4.1
     */
    double getFullVoltage();

    void setFullVoltage(double fullVoltage);

    /**
     * @return the battery state of charge in percent, in the range 0..100
     */
    int getStateOfChargeInPercent();

    void setStateOfChargeInPercent(int stateOfChargeInPercent);

    /**
     * @return the content of the sixth field, whose meaning is not yet understood, e.g., "DC"; {@code null} if the
     *         field is empty
     */
    String getIndicator();

    /**
     * @param indicator
     *            the content for the sixth field; {@code null} produces an empty field
     */
    void setIndicator(String indicator);
}
