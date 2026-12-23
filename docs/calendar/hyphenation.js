// SPDX-License-Identifier: Apache-2.0
import createHyphenator from './vendor/hyphen.js';
import german from './vendor/hyphen-de.js';
import english from './vendor/hyphen-en.js';
const de = createHyphenator(german), en = createHyphenator(english);
function offsets(parts) {
  let offset = 0;
  return parts.slice(0, -1).map(part => (offset += part.length));
}

/**
 * Gallery titles have no language metadata; the month-name language does not
 * describe them. For Latin words use only break positions accepted by both
 * German and English dictionary patterns. German-specific letters select the
 * German patterns. Explicit soft hyphens take precedence, and unsupported
 * scripts and acronyms remain intact rather than receiving invented syllables.
 */
export function wordBreaks(value) {
  const word = value.replaceAll('\u00ad', ''), breaks = [];
  const lexical = word.match(/^[^\p{L}\p{N}]*([\p{L}]+)[^\p{L}\p{N}]*$/u);
  const letters = lexical?.[1], prefix = letters ? word.indexOf(letters) : 0;
  if (value.includes('\u00ad')) breaks.push(...offsets(value.split('\u00ad')));
  else if (letters && /^[A-Za-zÄÖÜäöüß]+$/u.test(letters) && !/^[A-ZÄÖÜ]+$/u.test(letters)) {
    const germanBreaks = offsets(de(letters).split('\u00ad'));
    const englishBreaks = new Set(offsets(en(letters).split('\u00ad')));
    breaks.push(...germanBreaks.filter(index => /[ÄÖÜäöüß]/u.test(letters) || englishBreaks.has(index)).map(index => prefix + index));
  }
  return { word, breaks };
}

/** All offsets refer to the original words, even after a word spans two lines. */
export function labelBreaks(value) {
  const opportunities = [];
  let text = '';
  for (const token of String(value).normalize('NFC').replace(/\s+/gu, ' ').trim().split(' ')) {
    if (text) { opportunities.push({ end: text.length, next: text.length + 1, suffix: '', wordBoundary: true }); text += ' '; }
    // Existing hyphens already mark a readable boundary. Keep them visible once.
    for (const part of token.split(/([-\u2010])/u)) {
      if (/^[-\u2010]$/u.test(part)) {
        text += part;
        opportunities.push({ end: text.length, next: text.length, suffix: '', wordBoundary: true });
      } else {
        const { word, breaks } = wordBreaks(part);
        for (const index of breaks) opportunities.push({ end: text.length + index, next: text.length + index, suffix: '-', wordBoundary: false });
        text += word;
      }
    }
  }
  return { text, opportunities };
}
