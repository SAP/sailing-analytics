// SPDX-License-Identifier: Apache-2.0
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { runInThisContext } from 'node:vm';
import { prepareDocument } from '../../docs/calendar/pdf.js';
import { LAYOUT, scene, monthDays, cropBox, printSize, wrapLabel } from '../../docs/calendar/layout.js';
import { wordBreaks } from '../../docs/calendar/hyphenation.js';
import { LOCALES, MONTHS, supportedLocale } from '../../docs/calendar/locales.js';
import { preferredLocale, setLocale, t } from '../../docs/calendar/i18n.js';
import { buildCandidates, photoClasses, sourceURL, eventURL, configureTransport, loadGalleries } from '../../docs/calendar/sources.js';
import { Selection, acceptable, allowed, validateManifest, portablePhoto } from '../../docs/calendar/selection.js';
// Exercise the exact browser bundles, including their resolved embedded modules.
for (const file of ['pdf-lib.min.js', 'fontkit.min.js']) runInThisContext(await readFile(new URL(`../../docs/calendar/vendor/${file}`, import.meta.url), 'utf8'));
const { PDFLib, fontkit } = globalThis;
const { PDFDocument } = PDFLib;
const document = await PDFDocument.create();
document.registerFontkit(fontkit);
const fonts = { regular: await document.embedFont(await readFile(new URL('../../docs/calendar/assets/DejaVuSans.ttf', import.meta.url))),
  bold: await document.embedFont(await readFile(new URL('../../docs/calendar/assets/DejaVuSans-Bold.ttf', import.meta.url))),
  months: await document.embedFont(await readFile(new URL('../../docs/calendar/assets/CalendarMonths.ttf', import.meta.url))) };
const settings = { year: 2027, language: 'en', page_mm: [420, 297], opacity: 0.78, seed: 'test', min_dpi: 80, max_tp52: 1, max_dpi: 300 };
const photo = i => ({ event_id: `event-${i}`, event: `Sailing event ${i}`, event_year: 2010 + i, series: `Series ${i}`,
  source: 'https://www.sapsailing.com/', classes: [`Class ${i}`], url: `https://media.sapsailing.com/${i}.jpg`,
  width: 3000, height: 2200, crop_focus: [0.5, 0.5], event_url: eventURL(`event-${i}`), credit: '' });

test('layout preserves equal text-edge gaps, blue Sundays and year alignment for every month', () => {
  for (const year of [2027, 2028, 2100]) for (let month = 1; month <= 12; month++) {
    const ops = scene(photo(0), month, { ...settings, year }, fonts);
    const days = ops.filter(op => op.type === 'text' && /^\d+$/u.test(op.text));
    assert.equal(days.length, monthDays(year, month).length);
    const gaps = days.slice(1).map((day, i) => day.x - days[i].x - fonts[days[i].bold ? 'bold' : 'regular'].widthOfTextAtSize(days[i].text, 15));
    assert.ok(Math.max(...gaps) - Math.min(...gaps) < 0.00001);
    const last = days.at(-1);
    assert.ok(Math.abs(last.x + fonts[last.bold ? 'bold' : 'regular'].widthOfTextAtSize(last.text, 15) - (LAYOUT.barRight - 12)) < 0.00001);
    days.forEach(day => assert.equal(day.color, day.bold ? '#008fcc' : '#252f37'));
  }
  assert.equal(monthDays(2028, 2).length, 29);
  assert.equal(monthDays(2100, 2).length, 28);
});

test('panel gaps are symmetrical and long labels keep the website inside the panel', () => {
  const l = LAYOUT;
  const gap = (l.barX + l.slant - l.margin - l.logoWidth) / Math.hypot(1, l.slant / l.panelHeight);
  assert.ok(Math.abs(gap - (l.qrX - l.barRight - l.edge)) < 0.00001);
  for (const event of ['A very long international championship name '.repeat(8), 'Donaudampfschifffahrtsgesellschaft'.repeat(7)]) {
    const ops = scene({ ...photo(0), event }, 1, settings, fonts);
    const label = ops.filter(op => op.type === 'text' && op.x > l.qrX);
    assert.equal(label.length, 4);
    assert.ok(label[2].text.endsWith('…'));
    assert.equal(label[3].text, 'sapsailing.com');
    assert.ok(label[3].y < l.y + l.panelHeight - 6);
    for (const text of label) assert.ok(text.x + fonts.regular.widthOfTextAtSize(text.text, text.size) <= l.qrX + l.qrWidth - 6 + 0.00001);
  }
});

test('crop focus always stays inside the original photograph', () => {
  for (const focus of [[0, 0], [1, 1], [0.2, 0.8]]) {
    const crop = cropBox(4000, 2400, 420 / 297, focus);
    assert.ok(crop.x >= 0 && crop.y >= 0 && crop.x + crop.width <= 4000 && crop.y + crop.height <= 2400);
  }
  assert.throws(() => cropBox(100, 100, 1, [NaN, 2]));
});

test('bleed expands every standard format without scaling furniture and counts towards source resolution', () => {
  for (const [page_mm, expected] of [[[297, 210], [303, 216]], [[420, 297], [426, 303]], [[594, 420], [600, 426]]]) {
    const trim = { ...settings, page_mm }, print = { ...trim, bleed_mm: 3 };
    assert.deepEqual(printSize(trim), page_mm, 'Older selections default to zero bleed.');
    assert.deepEqual(printSize(print), expected);
    assert.deepEqual(scene(photo(0), 1, print, fonts), scene(photo(0), 1, trim, fonts), 'Furniture stays at its trim-relative size and position.');
    for (const focus of [[0, 0], [0.2, 0.8], [1, 1]]) {
      const crop = cropBox(3000, 2200, expected[0] / expected[1], focus);
      assert.ok(Math.abs(crop.width / crop.height - expected[0] / expected[1]) < 0.00001);
      assert.ok(crop.x >= 0 && crop.y >= 0 && crop.x + crop.width <= 3000 && crop.y + crop.height <= 2200);
    }
  }
  const small = { ...photo(0), width: 1188, height: 840 }, trim = { ...settings, page_mm: [297, 210], min_dpi: 100 };
  assert.equal(acceptable(small, trim), true);
  assert.equal(acceptable(small, { ...trim, bleed_mm: 3 }), false, 'Minimum resolution includes the extra printed area.');
});

test('QR labels use measured syllable boundaries, preserve punctuation and reserve ellipsis width', () => {
  const measure = (text, size) => fonts.regular.widthOfTextAtSize(text, size);
  assert.deepEqual(wrapLabel('Internationale Schweizermeisterschaft der Yngling 2024', 99, measure),
    ['Internationale', 'Schweizermeister-', 'schaft der Yngling…']);
  assert.deepEqual(wrapLabel('Schweizermeisterschaft,', 99, measure), ['Schweizermeister-', 'schaft,']);
  assert.deepEqual(wrapLabel('Schweizermeister-schaft', 99, measure), ['Schweizermeister-', 'schaft']);
  assert.deepEqual(wrapLabel('championship', measure('champi-', 9), measure), ['champi-', 'onship']);
  assert.deepEqual(wrapLabel('Sail\u00ading', measure('Sail-', 9), measure), ['Sail-', 'ing']);
  assert.ok(!wordBreaks('championship').breaks.includes(10), 'Do not split championship as champions-hip.');
  assert.deepEqual(wordBreaks('TP52').breaks, []);
  assert.deepEqual(wordBreaks('Österreichische').breaks, [2, 5, 8, 11]);
  for (const label of ['Schweizermeisterschaft'.repeat(6), 'A'.repeat(100), '🏄🏽‍♀️'.repeat(12)]) {
    for (const width of [0, 3, 25, 99]) {
      const lines = wrapLabel(label, width, measure);
      assert.ok(lines.length <= 3);
      for (const line of lines) assert.ok(measure(line, 9) <= width);
      assert.ok(!lines.join('').includes('\u00ad'));
    }
  }
});

test('all Sailing locales have complete messages, matching placeholders and independent month settings', async () => {
  const configuration = await readFile(new URL('../../java/com.sap.sailing.gwt.ui/src/main/java/com/sap/sailing/gwt/common/SailingLocalesAllPermutations.gwt.xml', import.meta.url), 'utf8');
  assert.deepEqual(Object.keys(LOCALES), configuration.match(/name="locale" values="([^"]+)"/u)[1].split(','));
  const english = (await import('../../docs/calendar/messages/en.js')).default;
  const parameters = text => [...text.matchAll(/\{(\w+)\}/gu)].map(match => match[1]).sort();
  const saved = { ...settings, photos: Array.from({ length: 13 }, (_, i) => photo(i)) };
  try {
    for (const locale of Object.keys(LOCALES)) {
      const messages = (await import(`../../docs/calendar/messages/${locale}.js`)).default;
      assert.deepEqual(Object.keys(messages).sort(), Object.keys(english).sort(), locale);
      for (const [key, value] of Object.entries(messages)) {
        assert.ok(value.trim(), `${locale}/${key}`);
        assert.deepEqual(parameters(value), parameters(english[key]), `${locale}/${key}`);
      }
      await setLocale(locale);
      assert.equal(t('replace', { name: 'April' }), messages.replace.replace('{name}', 'April'));
      assert.equal(validateManifest({ ...saved, language: locale }).settings.language, locale);
      assert.equal(validateManifest(saved).settings.language, 'en', 'UI changes must not alter imported month language.');
      assert.equal(new Set(MONTHS[locale]).size, 12);
    }
    assert.equal(preferredLocale(['xx', 'de-DE', 'en-US']), 'de');
    assert.equal(preferredLocale(['xx']), 'en');
    assert.equal(supportedLocale('pt_BR'), 'pt');
    assert.equal(supportedLocale('../../x'), undefined);
  } finally { await setLocale('en'); }
});

test('every localized month has embedded glyphs and aligns with the last date in PDF and preview', async () => {
  globalThis.PDFLib = PDFLib; globalThis.fontkit = fontkit;
  const assets = Object.fromEntries(await Promise.all([['regular', 'DejaVuSans.ttf'], ['bold', 'DejaVuSans-Bold.ttf'], ['months', 'CalendarMonths.ttf']]
    .map(async ([name, file]) => [name, await readFile(new URL('../../docs/calendar/assets/' + file, import.meta.url))])));
  const { pdf, fonts: embedded } = await prepareDocument(assets);
  const fontData = Object.fromEntries(Object.entries(assets).map(([name, bytes]) => [name, fontkit.create(bytes)]));
  for (const language of Object.keys(LOCALES)) for (let month = 1; month <= 12; month++) {
    const ops = scene(photo(0), month, { ...settings, language }, embedded);
    const title = ops.find(op => op.type === 'text');
    const font = embedded[title.font];
    for (const char of title.text) assert.ok(fontData[title.font].hasGlyphForCodePoint(char.codePointAt(0)), `${language}: ${char}`);
    assert.ok(Math.abs(title.x + font.widthOfTextAtSize(title.text, title.size) - (LAYOUT.barRight - 12)) < 0.00001);
    assert.ok(title.x > LAYOUT.barX + LAYOUT.slant);
    pdf.addPage().drawText(title.text, { font, size: title.size });
  }
  assert.equal((await PDFDocument.load(await pdf.save())).getPageCount(), 144);
});

test('candidate metadata respects environment links and does not claim an exact class at mixed events', () => {
  const source = 'https://my.sapsailing.com/';
  const images = [{ sourceURL: 'https://media.sapsailing.com/photo.jpg', tags: ['Gallery'], title: 'Sailing' }];
  const events = [{ id: 'remote', name: 'Cup 2025', startDate: Date.UTC(2025, 1), venue: { courseAreas: [{ id: 'a' }] }, images }];
  const candidates = buildCandidates(events, [{ boatclass: '29er', courseAreaIds: ['a'] }, { boatclass: '420', courseAreaIds: ['a'] }], source);
  assert.deepEqual(candidates[0].classes, ['29er', '420']);
  assert.match(candidates[0].class_basis, /unconfirmed/u);
  assert.ok(candidates[0].event_url.startsWith(source));
  assert.deepEqual(photoClasses({ ...images[0], title: '29er racing' }, ['29er', '420']).classes, ['29er']);
  assert.equal(sourceURL('https://sapsailing.com'), 'https://www.sapsailing.com/');
  assert.throws(() => sourceURL('javascript:alert(1)'));
});

test('live discovery includes unfeatured remote galleries, deduplicates URLs and reports unavailable sources', async () => {
  const originalFetch = globalThis.fetch, calls = [];
  configureTransport('');
  globalThis.fetch = async url => {
    calls.push(url);
    const host = new URL(url).hostname;
    let data;
    if (url.endsWith('remoteserverreference')) data = [{ url: 'https://my.sapsailing.com', include: false }, { url: 'https://lyc.sapsailing.com', eventIds: ['other'] }, { url: 'https://failed.sapsailing.com' }];
    else if (host === 'failed.sapsailing.com') throw new Error('Unavailable');
    else if (url.endsWith('regattas')) {
      if (host === 'lyc.sapsailing.com') throw new Error('No regattas');
      data = [];
    } else data = [{ id: host, name: 'Cup 2025', startDate: Date.UTC(2025, 0), images: [
      { sourceURL: 'https://media.sapsailing.com/shared.jpg', tags: ['Gallery'] },
      { sourceURL: `https://media.sapsailing.com/${host}.jpg`, tags: ['Gallery'] }] }];
    return new Response(JSON.stringify(data));
  };
  try {
    const result = await loadGalleries();
    assert.equal(result.candidates.length, 4);
    assert.equal(result.sources.find(s => s.url.includes('failed')).status, 'unavailable');
    assert.equal(result.sources.find(s => s.url.includes('lyc')).status, 'partial');
    assert.ok(calls.includes('https://my.sapsailing.com/sailingserver/api/v1/events'));
  } finally { globalThis.fetch = originalFetch; }
});

test('parallel replacements recheck event collisions and preserve another page’s crop', async () => {
  const initial = Array.from({ length: 13 }, (_, i) => photo(i));
  const shared = { ...photo(50), event_id: 'shared', source: 'https://my.sapsailing.com/', classes: ['Novel'], event_year: 2000 };
  const fallback = { ...photo(70), classes: ['Class 5'], source: initial[0].source, event_year: initial[6].event_year };
  const waiting = [];
  const selection = new Selection([{ ...shared, url: 'https://media.sapsailing.com/a.jpg' }, { ...shared, url: 'https://media.sapsailing.com/b.jpg' }, fallback], settings,
    p => p.event_id === 'shared' ? new Promise(resolve => waiting.push(() => resolve(p))) : Promise.resolve(p));
  selection.photos = structuredClone(initial);
  const one = selection.replace(1), two = selection.replace(2);
  assert.equal(waiting.length, 2);
  assert.throws(() => selection.swap(0, 1), /Wait/u);
  await assert.rejects(selection.replace(1), /already/u);
  selection.photos[4].crop_focus = [0.2, 0.8];
  waiting[1](); await two; waiting[0](); await one;
  assert.equal(selection.photos.filter(p => p.event_id === 'shared').length, 1);
  assert.equal(selection.photos.length, 13);
  assert.deepEqual(selection.photos[4].crop_focus, [0.2, 0.8]);
  assert.equal(selection.pending.size, 0);
  assert.equal(selection.reserved.size, 0);
  assert.equal(selection.photos[3].url, initial[3].url);
  selection.undo(1); assert.equal(selection.photos[1].url, initial[1].url);
});

test('failed replacements release reservations and allow retrying a transient download failure', async () => {
  let fails = true;
  const selection = new Selection([photo(70)], settings, async p => {
    if (fails) throw new Error('Transient failure');
    return p;
  });
  selection.photos = Array.from({ length: 13 }, (_, i) => photo(i));
  const original = selection.photos[2];
  await assert.rejects(selection.replace(2), /Transient failure/u);
  assert.equal(selection.photos[2], original);
  assert.equal(selection.pending.size, 0);
  assert.equal(selection.reserved.size, 0);
  fails = false;
  await selection.replace(2);
  assert.equal(selection.photos[2].event_id, 'event-70');
});

test('diversity rules reject duplicate bytes, nearby hashes, repeated years and excess TP52', () => {
  const candidate = { ...photo(1), sha256: 'abc', difference_hash: '0000000000000000' };
  assert.equal(allowed(candidate, [{ ...photo(2), sha256: 'abc' }], settings), false);
  assert.equal(allowed(candidate, [{ ...photo(2), difference_hash: '0000000000000007' }], settings), false);
  assert.equal(allowed(candidate, [3, 4, 5].map(i => ({ ...photo(i), event_year: candidate.event_year })), settings), false);
  assert.equal(allowed({ ...candidate, series: 'TP52' }, [{ ...photo(2), series: 'TP52' }], settings), false);
});

test('weighted event sampling avoids gallery-size bias and remains reproducible with an explicit seed', async () => {
  const small = photo(0), large = Array.from({ length: 200 }, (_, i) => ({ ...photo(i + 1), event_id: 'large', classes: small.classes }));
  const candidates = [small, ...large], selected = [];
  for (let i = 0; i < 200; i++) {
    const selection = new Selection(candidates, { ...settings, seed: 'gallery-balance-' + i }, async p => p);
    selected.push(await selection.choose(0));
  }
  const smallCount = selected.filter(p => p.event_id === small.event_id).length;
  assert.ok(smallCount > 60 && smallCount < 140, `Small gallery chosen ${smallCount}/200 times; gallery size must not dominate.`);
  assert.ok(new Set(selected.map(p => p.url)).size > 50, 'Different seeds must offer different photographs.');
  const repeated = new Selection(candidates, { ...settings, seed: 'gallery-balance-0' }, async p => p);
  assert.equal((await repeated.choose(0)).url, selected[0].url);
});

test('saved selections round-trip crops and reject executable URLs and malformed settings', () => {
  const photos = Array.from({ length: 13 }, (_, i) => ({ ...photo(i), preview_url: 'blob:temporary', crop_focus: [0.2, 0.8] }));
  const saved = { ...settings, photos: photos.map(portablePhoto) };
  assert.equal(saved.photos[0].preview_url, undefined);
  assert.deepEqual(validateManifest(saved).photos[0].crop_focus, [0.2, 0.8]);
  assert.equal(validateManifest(saved).settings.bleed_mm, 0);
  for (const bleed_mm of [0, 2, 3, 5, 10, 2.5]) {
    const restored = validateManifest({ ...saved, bleed_mm });
    assert.equal(restored.settings.bleed_mm, bleed_mm);
    assert.deepEqual(restored.settings.page_mm, settings.page_mm);
    assert.deepEqual(restored.photos[0].crop_focus, [0.2, 0.8]);
  }
  for (const bleed_mm of [-1, 10.1, '3', NaN, Infinity]) assert.throws(() => validateManifest({ ...saved, bleed_mm }));
  assert.throws(() => validateManifest({ ...saved, year: 1 }));
  assert.throws(() => validateManifest({ ...saved, photos: [{ ...saved.photos[0], url: 'javascript:alert(1)' }, ...saved.photos.slice(1)] }));
});

test('PDF font embedding handles accented names and ellipsis across thirteen pages', async () => {
  globalThis.PDFLib = PDFLib; globalThis.fontkit = fontkit;
  const { pdf, fonts: embedded } = await prepareDocument({
    regular: await readFile(new URL('../../docs/calendar/assets/DejaVuSans.ttf', import.meta.url)),
    bold: await readFile(new URL('../../docs/calendar/assets/DejaVuSans-Bold.ttf', import.meta.url)),
  });
  for (let i = 0; i < 13; i++) {
    const page = pdf.addPage();
    page.drawText('Österreichische Jugendmeisterschaft · ČNR · Travemünder Woche …', { font: embedded.regular, size: 9 });
    page.drawText(String(i + 1), { font: embedded.bold, size: 15 });
  }
  const bytes = await pdf.save();
  assert.equal((await PDFLib.PDFDocument.load(bytes)).getPageCount(), 13);
  assert.ok(bytes.length < 1500000, 'Embed each font once, not once per page.');
});
