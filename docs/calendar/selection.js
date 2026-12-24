// SPDX-License-Identifier: Apache-2.0
import { eventURL, seriesKey, sourceURL, SITE } from './sources.js';
import { LOCALES } from './locales.js';
import { printSize } from './layout.js';
import { t } from './i18n.js';
export function randomGenerator(seed) {
  let state = 2166136261;
  for (const char of String(seed)) state = Math.imul(state ^ char.charCodeAt(0), 16777619);
  return () => {
    state += 0x6D2B79F5;
    let value = Math.imul(state ^ state >>> 15, 1 | state);
    value ^= value + Math.imul(value ^ value >>> 7, 61 | value);
    return ((value ^ value >>> 14) >>> 0) / 4294967296;
  };
}
export function effectiveDpi(photo, page = [420, 297]) {
  return Math.min(photo.width / (page[0] / 25.4), photo.height / (page[1] / 25.4));
}
export function acceptable(photo, settings) {
  const ratio = photo.width / photo.height;
  return ratio >= 1.2 && ratio <= 2.3 && effectiveDpi(photo, printSize(settings)) >= settings.min_dpi;
}
function tp52(photo) { return photo.series === 'TP52' || photo.classes.some(name => /tp\s?52/iu.test(name)); }
export function hashDistance(a, b) {
  let value = BigInt('0x' + a) ^ BigInt('0x' + b), count = 0;
  while (value) { value &= value - 1n; count++; }
  return count;
}
export function allowed(photo, others, settings) {
  const count = predicate => others.filter(predicate).length;
  const classCount = name => others.reduce((total, p) => total + (p.classes.includes(name) ? 1 / p.classes.length : 0), 0);
  return !others.some(p => p.event_id === photo.event_id || p.url === photo.url
      || (p.sha256 && p.sha256 === photo.sha256)
      || (p.difference_hash && photo.difference_hash && hashDistance(p.difference_hash, photo.difference_hash) <= 3))
    && count(p => p.event_year === photo.event_year) < 3
    && count(p => p.series === photo.series) < 2
    && (!tp52(photo) || count(tp52) < settings.max_tp52)
    && (!photo.classes.length || photo.classes.some(name => classCount(name) < 2));
}
function score(photo, others, settings) {
  const count = predicate => others.filter(predicate).length;
  const novelty = photo.classes.length ? photo.classes.reduce((sum, name) => sum + 1 / (1 + others.reduce(
    (total, p) => total + (p.classes.includes(name) ? 1 / p.classes.length : 0), 0)), 0) / photo.classes.length : 0.25;
  const resolution = photo.width && photo.height ? Math.min(1, effectiveDpi(photo, printSize(settings)) / 200) : 0.3;
  return 5 * novelty + 2 / (1 + count(p => p.event_year === photo.event_year))
    + 2 / (1 + count(p => p.series === photo.series)) + 2 / (1 + count(p => p.source === photo.source)) + resolution;
}

/**
 * Sample events before photographs so a large gallery does not get hundreds of
 * lottery tickets against a small one. Exponential random keys give every
 * eligible event a chance; squared diversity weights favor variety without the
 * guaranteed winners caused by adding bounded noise to a deterministic score.
 * The seeded ordering remains reproducible and supplies fallbacks for failed
 * downloads. Eligibility is rechecked when each photograph commits.
 */
function rankedCandidates(candidates, others, settings, rng) {
  const events = new Map();
  const key = weight => -Math.log(1 - rng()) / weight;
  for (const photo of candidates) {
    if (!events.has(photo.event_id)) events.set(photo.event_id, []);
    events.get(photo.event_id).push({ photo, weight: score(photo, others, settings) ** 2 });
  }
  return [...events.values()].map(photos => ({ photos,
    key: key(photos.reduce((sum, candidate) => sum + candidate.weight, 0) / photos.length) }))
    .sort((a, b) => a.key - b.key)
    .flatMap(({ photos }) => photos.map(candidate => ({ photo: candidate.photo, key: key(candidate.weight) }))
      .sort((a, b) => a.key - b.key));
}

/** Each commit runs synchronously after its final eligibility check. No lock spans a fetch. */
export class Selection {
  constructor(candidates, settings, loadPhoto) {
    this.candidates = candidates; this.settings = settings; this.loadPhoto = loadPhoto;
    this.photos = []; this.history = new Map(); this.pending = new Set(); this.seen = new Set(); this.reserved = new Set();
    this.sequence = 0;
  }
  async choose(index) {
    const rng = randomGenerator(`${this.settings.seed}:${this.sequence++}`);
    const kept = () => this.photos.filter((_, i) => i !== index);
    const ranked = rankedCandidates(this.candidates.filter(p => !this.seen.has(p.url)
      && (!p.width || !p.height || acceptable(p, this.settings)) && allowed(p, kept(), this.settings)), kept(), this.settings, rng);
    const failures = new Map();
    let selected, attempts = 0, lastError = '';
    for (const { photo } of ranked) {
      if (!selected && attempts < 100 && (failures.get(photo.event_id) || 0) < 8
          && !this.seen.has(photo.url) && !this.reserved.has(photo.url) && allowed(photo, kept(), this.settings)) {
        attempts++;
        this.reserved.add(photo.url);
        try {
          const loaded = { ...photo, ...await this.loadPhoto(photo), crop_focus: [...photo.crop_focus] };
          // Other pages may have committed while this photograph was downloading.
          if (acceptable(loaded, this.settings) && allowed(loaded, kept(), this.settings)) {
            const previous = this.photos[index];
            if (previous) this.history.set(index, previous);
            this.photos[index] = loaded;
            this.seen.add(photo.url);
            selected = loaded;
          } else failures.set(photo.event_id, (failures.get(photo.event_id) || 0) + 1);
        } catch (error) {
          failures.set(photo.event_id, (failures.get(photo.event_id) || 0) + 1);
          lastError = error.message;
        } finally { this.reserved.delete(photo.url); }
      }
    }
    if (!selected) throw new Error(t('noPhoto') + (lastError ? ' ' + t('lastDownload', { error: lastError }) : ''));
    return selected;
  }
  async replace(index) {
    if (!Number.isInteger(index) || index < 0 || index >= this.photos.length) throw new Error(t('invalidPage'));
    if (this.pending.has(index)) throw new Error(t('alreadyReplacing'));
    this.pending.add(index);
    let result;
    try { result = await this.choose(index); }
    finally { this.pending.delete(index); }
    return result;
  }
  async fill(progress) {
    while (this.photos.length < 13) {
      await this.choose(this.photos.length);
      progress(this.photos.length);
    }
  }
  requireIdle() { if (this.pending.size) throw new Error(t('wait')); }
  undo(index) {
    this.requireIdle();
    const previous = this.history.get(index);
    if (previous) {
      if (!allowed(previous, this.photos.filter((_, i) => i !== index), this.settings)) throw new Error(t('conflict'));
      this.history.set(index, this.photos[index]); this.photos[index] = previous;
    }
  }
  swap(a, b) {
    this.requireIdle();
    [this.photos[a], this.photos[b]] = [this.photos[b], this.photos[a]];
    const before = this.history.get(a), after = this.history.get(b);
    this.history.delete(a); this.history.delete(b);
    if (before) this.history.set(b, before);
    if (after) this.history.set(a, after);
  }
}

export function portablePhoto(photo) {
  const { preview_url, ...saved } = photo;
  return saved;
}
export function validateManifest(value) {
  if (!value || !Array.isArray(value.photos) || value.photos.length !== 13) throw new Error(t('invalidManifest'));
  const settings = { year: Number(value.year), language: value.language || 'en',
    page_mm: value.page_mm || [420, 297], bleed_mm: value.bleed_mm ?? 0, opacity: value.opacity ?? 0.78, seed: String(value.seed ?? 'imported'),
    min_dpi: value.min_dpi ?? 80, max_tp52: value.max_tp52 ?? 1, max_dpi: value.max_dpi ?? 300 };
  if (!Number.isInteger(settings.year) || settings.year < 1900 || settings.year > 9999
      || !Object.hasOwn(LOCALES, settings.language) || !Array.isArray(settings.page_mm) || settings.page_mm.length !== 2
      || !settings.page_mm.every(n => Number.isFinite(n) && n >= 100 && n <= 1000)
      || settings.page_mm[0] <= settings.page_mm[1] || Math.abs(settings.page_mm[0] / settings.page_mm[1] - 420 / 297) > 0.02
      || !Number.isFinite(settings.bleed_mm) || settings.bleed_mm < 0 || settings.bleed_mm > 10
      || !Number.isFinite(settings.opacity) || settings.opacity < 0.3 || settings.opacity > 1
      || !Number.isFinite(settings.min_dpi) || settings.min_dpi < 20 || settings.min_dpi > 600
      || !Number.isInteger(settings.max_tp52) || settings.max_tp52 < 0 || settings.max_tp52 > 13
      || !Number.isFinite(settings.max_dpi) || settings.max_dpi < 72 || settings.max_dpi > 300) {
    throw new Error(t('invalidSettings'));
  }
  const photos = value.photos.map(photo => {
    const url = new URL(photo.url);
    if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password
        || typeof photo.event !== 'string' || !photo.event_id) throw new Error(t('invalidPhoto'));
    const source = sourceURL(photo.source || SITE), focus = photo.crop_focus || [0.5, 0.5];
    if (!Array.isArray(focus) || focus.length !== 2 || !focus.every(n => Number.isFinite(n) && n >= 0 && n <= 1)
        || (photo.sha256 && !/^[0-9a-f]{64}$/iu.test(photo.sha256))) throw new Error(t('invalidCrop'));
    return { url: url.href, event_id: String(photo.event_id), event: photo.event, event_year: Number(photo.event_year), source,
      event_url: eventURL(photo.event_id, source), classes: Array.isArray(photo.classes) ? photo.classes.map(String) : [],
      event_classes: Array.isArray(photo.event_classes) ? photo.event_classes.map(String) : [],
      class_basis: String(photo.class_basis || 'event classes; image class unconfirmed'), series: photo.series || seriesKey(photo.event),
      credit: String(photo.credit || ''), crop_focus: [...focus], sha256: photo.sha256 };
  });
  if (new Set(photos.map(photo => photo.url)).size !== 13) throw new Error(t('duplicatePhotos'));
  return { settings, photos };
}
