package com.sap.sailing.nmeaconnector.sentences.impl;

import com.sap.sailing.nmeaconnector.sentences.WindBotBATSentence;

import net.sf.marineapi.nmea.parser.SentenceParser;
import net.sf.marineapi.nmea.sentence.TalkerId;

/**
 * Parser for the WindBot battery status sentence described in {@link WindBotBATSentence}. It is registered with the
 * Marine API's {@link net.sf.marineapi.nmea.parser.SentenceFactory} for the combination of talker ID
 * {@link WindBotBATSentence#TALKER_ID} and sentence type {@link WindBotBATSentence#SENTENCE_ID} by
 * {@link com.sap.sailing.nmeaconnector.sentences.AdditionalSentenceParsers#register()}, so that it does not interfere with the SailTimer {@link BATParser}.
 * <p>
 *
 * When writing values, voltages are formatted with two decimals, the "empty" and "full" voltages with one decimal and
 * the current as an integer number of milliamperes, matching the format observed in the recordings.
 *
 * @author Axel Uhl
 */
public class WindBotBATParser extends SentenceParser implements WindBotBATSentence {
    private static final int VOLTAGE = 0;
    private static final int CURRENT_IN_MILLIAMPERES = 1;
    private static final int EMPTY_VOLTAGE = 2;
    private static final int FULL_VOLTAGE = 3;
    private static final int STATE_OF_CHARGE_IN_PERCENT = 4;
    private static final int INDICATOR = 5;
    private static final int FIELD_COUNT = 7;

    /**
     * Creates a new instance of WindBotBATParser.
     *
     * @param nmea
     *            WindBot BAT sentence String, e.g., {@code "$INBAT,4.16,-414,3.3,4.1,100,,*49"}
     */
    public WindBotBATParser(final String nmea) {
        super(nmea, SENTENCE_ID);
    }

    /**
     * Creates a new empty WindBot BAT sentence.
     *
     * @param talker
     *            Talker ID to set; WindBots use {@link WindBotBATSentence#TALKER_ID}
     */
    public WindBotBATParser(final TalkerId talker) {
        super(talker, SENTENCE_ID, FIELD_COUNT);
    }

    @Override
    public double getVoltage() {
        return getDoubleValue(VOLTAGE);
    }

    @Override
    public void setVoltage(final double voltage) {
        setDoubleValue(VOLTAGE, voltage, /* leading */ 1, /* decimals */ 2);
    }

    @Override
    public double getCurrentInMilliamperes() {
        return getDoubleValue(CURRENT_IN_MILLIAMPERES);
    }

    @Override
    public void setCurrentInMilliamperes(final double currentInMilliamperes) {
        setDoubleValue(CURRENT_IN_MILLIAMPERES, currentInMilliamperes, /* leading */ 1, /* decimals */ 0);
    }

    @Override
    public double getEmptyVoltage() {
        return getDoubleValue(EMPTY_VOLTAGE);
    }

    @Override
    public void setEmptyVoltage(final double emptyVoltage) {
        setDoubleValue(EMPTY_VOLTAGE, emptyVoltage, /* leading */ 1, /* decimals */ 1);
    }

    @Override
    public double getFullVoltage() {
        return getDoubleValue(FULL_VOLTAGE);
    }

    @Override
    public void setFullVoltage(final double fullVoltage) {
        setDoubleValue(FULL_VOLTAGE, fullVoltage, /* leading */ 1, /* decimals */ 1);
    }

    @Override
    public int getStateOfChargeInPercent() {
        return getIntValue(STATE_OF_CHARGE_IN_PERCENT);
    }

    @Override
    public void setStateOfChargeInPercent(final int stateOfChargeInPercent) {
        if (stateOfChargeInPercent < 0 || stateOfChargeInPercent > 100) {
            throw new IllegalArgumentException("State of charge must be in the range 0..100 but was "+stateOfChargeInPercent);
        }
        setIntValue(STATE_OF_CHARGE_IN_PERCENT, stateOfChargeInPercent);
    }

    @Override
    public String getIndicator() {
        return hasValue(INDICATOR) ? getStringValue(INDICATOR) : null;
    }

    @Override
    public void setIndicator(final String indicator) {
        setStringValue(INDICATOR, indicator);
    }
}
