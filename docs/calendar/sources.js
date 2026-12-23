// SPDX-License-Identifier: Apache-2.0
import { t } from './i18n.js';
export const SITE = 'https://www.sapsailing.com/';
let relay = '';
export function configureTransport(prefix) { relay = prefix; }

export function sourceURL(value) {
  const url = new URL(value);
  if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password) throw new Error(t('badEnvironment'));
  if (['sapsailing.com', 'www.sapsailing.com'].includes(url.hostname)) url.href = SITE;
  url.hash = ''; url.search = '';
  url.pathname = url.pathname.replace(/\/*$/u, '/');
  return url.href;
}
export function eventURL(id, source = SITE) { return `${sourceURL(source)}gwt/Home.html#/event/:eventId=${encodeURIComponent(id)}`; }
export function apiURL(name, source = SITE) { return `${sourceURL(source)}sailingserver/api/v1/${name}`; }

export async function fetchBytes(url, { refresh = false, timeout = 45000 } = {}) {
  const response = await fetch(relay ? relay + encodeURIComponent(url) : url, {
    credentials: 'omit', cache: refresh ? 'reload' : 'default', signal: AbortSignal.timeout(timeout),
  });
  if (!response.ok) throw new Error(t('httpError', { status: response.status, host: new URL(url).hostname }));
  return response;
}

async function catalog(name, source, refresh) {
  const url = apiURL(name, source), response = await fetchBytes(url, { refresh });
  const bytes = await response.arrayBuffer();
  const data = JSON.parse(new TextDecoder().decode(bytes));
  if (!Array.isArray(data) || data.some(item => !item || typeof item !== 'object')) throw new Error(t('badCatalog', { name }));
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  const sha256 = Array.from(new Uint8Array(digest), n => n.toString(16).padStart(2, '0')).join('');
  return { data, provenance: { url, sha256, retrieved_at: new Date().toISOString() } };
}

export function seriesKey(name) {
  const rules = [[/tp\s?52|52 super/iu, 'TP52'], [/extreme sailing/iu, 'Extreme Sailing Series'],
    [/league|liga|allsvenskan|ligue nationale/iu, 'Club leagues'], [/world cup/iu, 'World Cup'],
    [/kieler woche/iu, 'Kieler Woche'], [/travemünder/iu, 'Travemünder Woche'],
    [/youth.*world/iu, 'Youth World Championships'], [/čnr|námořní rallye/iu, 'Czech offshore championship']];
  const match = rules.find(([pattern]) => pattern.test(name));
  return match ? match[1] : name.toLowerCase().replace(/\b\d{4}\b/gu, '').replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
}
function canonicalClass(name) {
  const aliases = { '5o5': '505', 'laser int.': 'ILCA 7', 'laser radial': 'ILCA 6', 'laser 4.7': 'ILCA 4', 'nacra 17 foiling': 'Nacra 17', pwa: 'Windsurfing' };
  return aliases[name.toLowerCase()] || name;
}
export function photoClasses(image, classes) {
  const text = [image.title, image.subtitle, decodeURI(image.sourceURL), ...(image.tags || [])].join(' ');
  const found = classes.filter(name => {
    const aliases = { '505': ['505', '5o5'], 'ILCA 7': ['ILCA7', 'ILCA 7'], 'ILCA 6': ['ILCA6', 'ILCA 6', 'Laser Radial'] }[name] || [name];
    return aliases.some(alias => new RegExp(`(^|[^\\p{L}\\p{N}_])${alias.replace(/[.*+?^${}()|[\]\\]/gu, '\\$&')}($|[^\\p{L}\\p{N}_])`, 'iu').test(text));
  });
  return found.length === 1 ? { classes: found, class_basis: 'image metadata' }
    : { classes, class_basis: classes.length === 1 ? 'single-class event' : 'event classes; image class unconfirmed' };
}

export function buildCandidates(events, regattas, source, maxYear = new Date().getUTCFullYear()) {
  const byArea = new Map(), result = [];
  regattas.forEach(regatta => {
    if (regatta.boatclass) for (const area of regatta.courseAreaIds || []) {
      if (!byArea.has(String(area))) byArea.set(String(area), new Set());
      byArea.get(String(area)).add(canonicalClass(regatta.boatclass));
    }
  });
  for (const event of [...events].sort((a, b) => String(a.id).localeCompare(String(b.id)))) {
    const year = event.startDate == null ? NaN : new Date(event.startDate).getUTCFullYear();
    if (year >= 2010 && year <= maxYear && event.id && typeof event.name === 'string'
        && !/birthday|test event|training|test regatta/iu.test(event.name)) {
      const classes = [...new Set((event.venue?.courseAreas || []).flatMap(area => [...(byArea.get(String(area.id)) || [])]))]
        .filter(name => !['SAP', 'OPEN', 'MDM'].includes(name)).sort();
      const sizes = new Map((event.imageSizes || []).map(size => [size.imageURL, size]));
      for (const image of [...(event.images || [])].sort((a, b) => (a.sourceURL || '').localeCompare(b.sourceURL || ''))) {
        if (image.tags?.some(tag => tag.toLowerCase() === 'gallery') && /^https?:\/\//u.test(image.sourceURL || '')) {
          try {
            const url = new URL(image.sourceURL).href;
            const label = [image.title, image.subtitle, decodeURI(url)].join(' ');
            if (!/prize.?giving|award.?ceremony|opening.?ceremony|podium|poster|logo/iu.test(label)) {
              result.push({ url, event_id: String(event.id), event: event.name, event_year: year,
                event_url: eventURL(event.id, source), source, event_classes: classes, ...photoClasses(image, classes),
                series: seriesKey(event.name), title: image.title || '', subtitle: image.subtitle || '',
                credit: image.copyright || '', width: image.widthInPixel || sizes.get(url)?.imageWidth,
                height: image.heightInPixel || sizes.get(url)?.imageHeight, crop_focus: [0.5, 0.5] });
            }
          } catch { /* A malformed image URL must not hide the rest of an event. */ }
        }
      }
    }
  }
  return result;
}

export async function loadGalleries({ refresh = false, progress = () => {} } = {}) {
  const sources = new Map([[SITE, { url: SITE, name: 'SAP Sailing' }]]);
  const discovery = { url: apiURL('remoteserverreference'), status: 'ok' };
  progress(t('discovering'));
  try {
    const registry = await catalog('remoteserverreference', SITE, refresh);
    Object.assign(discovery, registry.provenance);
    for (const reference of registry.data) {
      try {
        const url = sourceURL(reference.url);
        // include/eventIds select homepage features, not this gadget's gallery scope.
        if (!sources.has(url)) sources.set(url, { url, name: reference.name || new URL(url).hostname });
      } catch { /* Keep valid references even if one entry is malformed. */ }
    }
  } catch (error) { Object.assign(discovery, { status: 'unavailable', error: error.message }); }
  const ordered = [...sources.values()].sort((a, b) => (a.url === SITE ? -1 : b.url === SITE ? 1 : a.url.localeCompare(b.url)));
  let next = 0, completed = 0;
  const groups = new Array(ordered.length);
  await Promise.all(Array.from({ length: Math.min(4, ordered.length) }, async () => {
    while (next < ordered.length) {
      const index = next++, source = ordered[index];
      source.catalogs = {};
      try {
        const events = await catalog('events', source.url, refresh);
        source.catalogs.events = events.provenance;
        let regattas = [];
        try {
          const loaded = await catalog('regattas', source.url, refresh);
          regattas = loaded.data; source.catalogs.regattas = loaded.provenance;
        } catch (error) { source.regattas_error = error.message; }
        groups[index] = buildCandidates(events.data, regattas, source.url);
        Object.assign(source, { status: source.regattas_error ? 'partial' : 'ok', events: events.data.length, candidates: groups[index].length });
      } catch (error) {
        Object.assign(source, { status: 'unavailable', error: error.message, candidates: 0 });
        groups[index] = [];
      }
      progress(t('loadedSources', { count: ++completed, total: ordered.length }));
    }
  }));
  const unique = new Map();
  groups.flat().forEach(photo => { if (!unique.has(photo.url)) unique.set(photo.url, photo); });
  if (!unique.size) throw new Error(t('noGalleries'));
  return { candidates: [...unique.values()], sources: ordered, source_discovery: discovery };
}
