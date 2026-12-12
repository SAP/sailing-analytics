/*
 * SentenceFactory.java
 * Copyright (C) 2010 Kimmo Tuukkanen
 *
 * This file is part of Java Marine API.
 * <http://ktuukkan.github.io/marine-api/>
 *
 * Java Marine API is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * Java Marine API is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public License
 * for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Java Marine API. If not, see <http://www.gnu.org/licenses/>.
 */
package net.sf.marineapi.nmea.parser;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.sf.marineapi.nmea.sentence.Sentence;
import net.sf.marineapi.nmea.sentence.SentenceId;
import net.sf.marineapi.nmea.sentence.TalkerId;

/**
 * Factory for creating sentence parsers.
 * <p>
 * Custom parsers may be implemented and registered in factory as follows:
 * <ol>
 * <li>Define a sentence interface by extending the {@link Sentence} interface
 * (e.g. <code>com.acme.XYZSentence</code>).</li>
 * <li>Implement the interface in a class that extends {@link SentenceParser},
 * (e.g. <code>com.acme.XYZParser</code>).</li>
 * <li>Use the protected getters and setters in <code>SentenceParser</code> to
 * read and write sentence data.</li>
 * <li>Add a constructor in <code>XYZParser</code> with <code>String</code>
 * parameter, i.e. the sentence to be parsed. Pass this parameter to
 * {@link SentenceParser#SentenceParser(String, String)} with expected sentence
 * type (e.g. <code>"XYZ"</code>).</li>
 * <li>Add another constructor with {@link TalkerId} parameter. Pass this
 * parameter to {@link SentenceParser#SentenceParser(TalkerId, String, int)}
 * with sentence type and number of data fields.</li>
 * <li>Register <code>XYZParser</code> in <code>SentenceFactory</code> by using
 * the {@link #registerParser(String, Class)} method.</li>
 * <li>Use {@link SentenceFactory#createParser(String)} or
 * {@link SentenceFactory#createParser(TalkerId, String)} to obtain an instance
 * of your parser. In addition, {@link net.sf.marineapi.nmea.io.SentenceReader}
 * will dispatch instances of <code>XYZSentence</code> when "XYZ" sentences are
 * read from data source.</li>
 * </ol>
 * <p>
 * Parsers are normally selected by sentence type only, regardless of the
 * talker ID. Some devices, however, use the same non-standard sentence type
 * with different formats; for example, SailTimer wind vanes send
 * <code>$WIBAT,a,b</code> while WindBots send a seven-field
 * <code>$INBAT</code> sentence. For such cases, a parser can additionally be
 * registered for a specific combination of talker ID and sentence type with
 * {@link #registerParser(TalkerId, String, Class)}. Such a talker-specific
 * parser takes precedence over a parser registered for the sentence type
 * alone, which in turn remains the fallback for all other talkers.
 *
 * @author Kimmo Tuukkanen
 */
public final class SentenceFactory {

	// map that holds registered sentence types and parser classes
	private static Map<String, Class<? extends SentenceParser>> parsers;

	// map that holds parser classes registered for a specific talker, keyed
	// by getTalkerSpecificKey(talker, type); takes precedence over parsers
	private static Map<String, Class<? extends SentenceParser>> talkerSpecificParsers;

	// singleton factory instance
	private static volatile SentenceFactory instance;

	/**
	 * Constructor.
	 */
	private SentenceFactory() {
	    reset();
	}

	/**
	 * Creates a parser for specified NMEA 0183 sentence String. The parser
	 * implementation is selected from registered parsers according to sentence
	 * type. The returned instance must be cast in to correct sentence
	 * interface, for which the type should first be checked by using the
	 * {@link Sentence#getSentenceId()} method.
	 *
	 * @param nmea NMEA 0183 sentence String
	 * @return Sentence parser instance for specified sentence
	 * @throws IllegalArgumentException If there is no parser registered for the
	 *             given sentence type
	 * @throws IllegalStateException If parser is found, but it does not
	 *             implement expected constructors or is otherwise unusable.
	 */
	public Sentence createParser(String nmea) {
		String sid = SentenceId.parseStr(nmea);
		return createParserImpl(parseTalkerStr(nmea), sid, nmea);
	}

	/**
 	 * Creates a parser for specified talker and sentence type. The returned
 	 * instance needs to be cast to corresponding sentence interface.
 	 *
	 * @param talker Sentence talker id
	 * @param type Sentence type
	 * @return Sentence parser of requested type.
	 * @throws IllegalArgumentException If talker id is null or if there is no
	 *             parser registered for given sentence type.
	 * @throws IllegalStateException If parser instantiation fails.
	 */
	public Sentence createParser(TalkerId talker, SentenceId type) {
		return createParser(talker, type.toString());
	}

	/**
	 * Creates a parser for specified talker and sentence type. This method is
	 * mainly intended to be used when custom parsers have been registered in
	 * the factory. The returned instance needs to be cast to corresponding
	 * sentence interface.
	 *
	 * @param talker Talker ID to use in parser
	 * @param type Type of the parser to create
	 * @return Sentence parser for requested type
	 * @throws IllegalArgumentException If talker id is null or if there is no
	 *             parser registered for given sentence type.
	 * @throws IllegalStateException If parser is found, but it does not
	 *             implement expected constructors or is otherwise unusable.
	 */
	public Sentence createParser(TalkerId talker, String type) {
		if (talker == null) {
			throw new IllegalArgumentException("TalkerId cannot be null");
		}
		return createParserImpl(talker.name(), type, talker);
	}

	/**
	 * Tells if the factory is able to create parser for specified sentence
	 * type. All {@link SentenceId} enum values should result returning
	 * <code>true</code> at all times.
	 *
	 * @param type Sentence type id, e.g. "GLL" or "GGA".
	 * @return true if type is supported, otherwise false.
	 */
	public boolean hasParser(String type) {
		return parsers.containsKey(type);
	}

	/**
	 * Tells if a parser has been registered specifically for the given
	 * combination of talker ID and sentence type using
	 * {@link #registerParser(TalkerId, String, Class)}. Parsers registered for
	 * the sentence type alone are not considered.
	 *
	 * @param talker Talker ID, e.g. {@link TalkerId#IN}
	 * @param type Sentence type id, e.g. "BAT"
	 * @return true if a talker-specific parser is registered, otherwise false.
	 */
	public boolean hasParser(TalkerId talker, String type) {
		return talkerSpecificParsers.containsKey(getTalkerSpecificKey(talker.name(), type));
	}

	/**
	 * Returns a list of currently parseable sentence types.
	 *
	 * @return List of sentence ids
	 */
	public List<String> listParsers() {
		Set<String> keys = parsers.keySet();
		return Arrays.asList(keys.toArray(new String[parsers.size()]));
	}

	/**
	 * Register a sentence parser to factory. After registration,
	 * {@link #createParser(String)} method can be used to obtain instances of
	 * registered parser.
	 * <p>
	 * Sentences supported by the library are registered automatically, but they
	 * can be overridden simply be registering a new parser implementation for
	 * chosen sentence type. That is, each sentence type can have only one
	 * parser registered at a time.
	 *
	 * @param type Sentence type id, e.g. "GGA" or "GLL".
	 * @param parser Class of parser implementation for given <code>type</code>.
	 */
	public void registerParser(String type,
		Class<? extends SentenceParser> parser) {
		checkConstructors(parser);
		parsers.put(type, parser);
	}

	/**
	 * Registers a sentence parser for a specific combination of talker ID and
	 * sentence type. When creating a parser, a talker-specific parser takes
	 * precedence over one registered with {@link #registerParser(String, Class)}
	 * for the same sentence type; sentences from all other talkers continue to
	 * use the latter. This allows different devices that use the same
	 * non-standard sentence type with different formats to be told apart, such
	 * as <code>$WIBAT</code> and <code>$INBAT</code>.
	 *
	 * @param talker Talker ID, e.g. {@link TalkerId#IN}
	 * @param type Sentence type id, e.g. "BAT"
	 * @param parser Class of parser implementation for given
	 *            <code>talker</code> and <code>type</code>.
	 */
	public void registerParser(final TalkerId talker, final String type,
		final Class<? extends SentenceParser> parser) {
		checkConstructors(parser);
		talkerSpecificParsers.put(getTalkerSpecificKey(talker.name(), type), parser);
	}

	private void checkConstructors(final Class<? extends SentenceParser> parser) {
		try {
			parser.getConstructor(new Class[] { String.class });
			parser.getConstructor(new Class[] { TalkerId.class });
		} catch (SecurityException e) {
			String msg = "Unable to register parser due security violation";
			throw new IllegalArgumentException(msg, e);
		} catch (NoSuchMethodException e) {
			String msg = "Required constructors not found; SentenceParser(String), SentenceParser(TalkerId)";
			throw new IllegalArgumentException(msg, e);
		}
	}

	/**
	 * Unregisters a parser class, regardless of sentence type(s) and talker
	 * ID(s) it is registered for.
	 *
	 * @param parser Parser implementation class for <code>type</code>.
	 * @see #registerParser(String, Class)
	 * @see #registerParser(TalkerId, String, Class)
	 */
	public void unregisterParser(Class<? extends SentenceParser> parser) {
		for (String key : parsers.keySet()) {
			if (parsers.get(key) == parser) {
				parsers.remove(key);
				break;
			}
		}
		talkerSpecificParsers.values().removeIf(c -> c == parser);
	}

	/**
	 * Creates a new parser instance with specified parameters. A parser
	 * registered for the combination of <code>talker</code> and
	 * <code>sid</code> takes precedence over one registered for
	 * <code>sid</code> alone.
	 *
	 * @param talker Talker ID string, e.g. "GP" or "P" for proprietary
	 *            sentences; need not be a valid {@link TalkerId}
	 * @param sid Sentence/parser type ID, e.g. "GGA" or "GLL"
	 * @param param Object to pass as parameter to parser constructor
	 * @return Sentence parser
	 */
	private Sentence createParserImpl(final String talker, String sid, Object param) {
		final Class<? extends SentenceParser> talkerSpecificParser = talkerSpecificParsers.get(getTalkerSpecificKey(talker, sid));
		final Class<? extends SentenceParser> c = talkerSpecificParser != null ? talkerSpecificParser : parsers.get(sid);
		if (c == null) {
			String msg = String.format("Parser for type '%s' not found", sid);
			throw new IllegalArgumentException(msg);
		}

		Sentence parser = null;
		Class<?> klass = param.getClass();

		try {
			Constructor<? extends SentenceParser> co = c.getConstructor(klass);
			parser = co.newInstance(param);

		} catch (NoSuchMethodException e) {
			String name = klass.getName();
			String msg = "Constructor with %s parameter not found";
			throw new IllegalStateException(String.format(msg, name), e);
		} catch (InstantiationException e) {
			throw new IllegalStateException("Unable to instantiate parser", e);
		} catch (IllegalAccessException e) {
			throw new IllegalStateException("Unable to access parser", e);
		} catch (InvocationTargetException e) {
			throw new IllegalStateException(
				"Unable to invoke parser constructor", e);
		}

		return parser;
	}

	/**
	 * Extracts the talker ID string from a sentence the same way as
	 * {@link TalkerId#parse(String)} does, but without requiring it to be a
	 * known {@link TalkerId} so that sentences from unknown talkers still
	 * reach the parser registered for their sentence type.
	 */
	private static String parseTalkerStr(final String nmea) {
		return nmea.startsWith("$P") ? "P" : nmea.substring(1, 3);
	}

	private static String getTalkerSpecificKey(final String talker, final String type) {
		// a comma cannot be part of a talker ID or sentence type
		return talker + "," + type;
	}

	/**
	 * Returns the singleton instance of <code>SentenceFactory</code>.
	 *
	 * @return SentenceFactory instance
	 */
	public synchronized static SentenceFactory getInstance() {
		if (instance == null) {
			instance = new SentenceFactory();
		}
		return instance;
	}

	/**
	 * Resets the factory in it's initial state, i.e. restores and removes all
	 * parsers the have been either removed or added.
	 */
	public void reset() {
		parsers = new HashMap<String, Class<? extends SentenceParser>>();
		talkerSpecificParsers = new HashMap<String, Class<? extends SentenceParser>>();
		registerParser("APB", APBParser.class);
		registerParser("ALK", STALKParser.class);
		registerParser("BOD", BODParser.class);
		registerParser("CUR", CURParser.class);
		registerParser("DBT", DBTParser.class);
		registerParser("DPT", DPTParser.class);
		registerParser("DTM", DTMParser.class);
		registerParser("GGA", GGAParser.class);
		registerParser("GLL", GLLParser.class);
		registerParser("GNS", GNSParser.class);
		registerParser("GSA", GSAParser.class);
		registerParser("GST", GSTParser.class);
		registerParser("GSV", GSVParser.class);
		registerParser("HDG", HDGParser.class);
		registerParser("HDM", HDMParser.class);
		registerParser("HDT", HDTParser.class);
		registerParser("MHU", MHUParser.class);
		registerParser("MMB", MMBParser.class);
		registerParser("MTA", MTAParser.class);
		registerParser("MTW", MTWParser.class);
		registerParser("MWV", MWVParser.class);
		registerParser("RMB", RMBParser.class);
		registerParser("RMC", RMCParser.class);
		registerParser("RPM", RPMParser.class);
		registerParser("ROT", ROTParser.class);
		registerParser("RTE", RTEParser.class);
		registerParser("RSA", RSAParser.class);
		registerParser("TTM", TTMParser.class);
		registerParser("VBW", VBWParser.class);
		registerParser("VDM", VDMParser.class);
		registerParser("VDO", VDOParser.class);
		registerParser("VDR", VDRParser.class);
		registerParser("VHW", VHWParser.class);
		registerParser("VLW", VLWParser.class);
		registerParser("VTG", VTGParser.class);
		registerParser("VWR", VWRParser.class);
		registerParser("VWT", VWTParser.class);
		registerParser("WPL", WPLParser.class);
		registerParser("XTE", XTEParser.class);
		registerParser("XDR", XDRParser.class);
		registerParser("ZDA", ZDAParser.class);
		registerParser("MDA", MDAParser.class);
		registerParser("MWD", MWDParser.class);
	}
}
