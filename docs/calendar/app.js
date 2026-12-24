// SPDX-License-Identifier: Apache-2.0
import { configureTransport, loadGalleries } from './sources.js';
import { Selection, portablePhoto, validateManifest } from './selection.js';
import { MediaStore } from './media.js';
import { loadResources, createPDF } from './pdf.js';
import { cardHTML, position } from './view.js';
import { LOCALES } from './locales.js';
import { printSize } from './layout.js';
import { t, getLocale, preferredLocale, setLocale, translatePage } from './i18n.js';
const $ = id => document.getElementById(id);
const media = new MediaStore(), errors = new Map(), crops = new Set();
const DRAFT = 'sap-sailing-calendar-v1';
const UI_LANGUAGE = 'sap-sailing-calendar-language';
let selection, galleries, assets, busy = true, savedDraft;
let settings = { year: new Date().getFullYear() + 1, language: 'en', page_mm: [420, 297], bleed_mm: 0, opacity: 0.78,
  seed: crypto.randomUUID().slice(0, 12), min_dpi: 80, max_tp52: 1, max_dpi: 300 };
function status(message, error = false) { $('status').textContent = message; $('status').classList.toggle('error', error); }
function viewState() { return { pending: selection.pending, history: selection.history, errors, crops }; }
function syncControls() {
  const pending = selection?.pending.size || 0, complete = selection?.photos.length === 13;
  document.querySelectorAll('button').forEach(button => {
    const index = Number(button.dataset.index), action = button.dataset.action;
    button.disabled = busy || (action === 'replace' || action === 'crop' ? selection?.pending.has(index) : pending > 0);
  });
  document.querySelectorAll('#settings input, #settings select').forEach(input => { input.disabled = busy || pending > 0; });
  document.querySelectorAll('.crop input').forEach(input => { input.disabled = busy || selection.pending.has(Number(input.dataset.index)); });
  $('export').disabled = $('save').disabled = busy || pending > 0 || !complete;
  $('restore').hidden = !savedDraft;
  $('refresh').disabled = busy || pending > 0;
  $('ui-language').disabled = busy || pending > 0;
}
function draw() {
  const [width, height] = printSize(settings), format = value => value.toLocaleString(getLocale(), { maximumFractionDigits: 2 });
  $('print-size').textContent = t('printSize', { width: format(width), height: format(height),
    trimWidth: format(settings.page_mm[0]), trimHeight: format(settings.page_mm[1]) });
  $('grid').innerHTML = selection ? selection.photos.map((photo, index) => cardHTML(photo, index, settings, assets, viewState())).join('') : '';
  syncControls();
}
function drawCard(index) {
  const element = $('card-' + index);
  if (element) element.outerHTML = cardHTML(selection.photos[index], index, settings, assets, viewState());
  syncControls();
}
function writeSettings() {
  for (const [id, value] of Object.entries({ year: settings.year, language: settings.language, size: settings.page_mm.join(','),
    bleed: settings.bleed_mm, opacity: settings.opacity, seed: settings.seed, 'min-dpi': settings.min_dpi, 'max-tp52': settings.max_tp52, 'max-dpi': settings.max_dpi })) {
    if (id === 'size' && ![...$(id).options].some(option => option.value === value)) {
      $(id).add(new Option(`${settings.page_mm.join(' × ')} mm`, value));
    }
    $(id).value = value;
  }
}
function readSettings() {
  if (!$('settings').reportValidity()) throw new Error(t('invalidSettings'));
  settings = { year: Number($('year').value), language: $('language').value, page_mm: $('size').value.split(',').map(Number),
    bleed_mm: Number($('bleed').value), opacity: Number($('opacity').value), seed: $('seed').value, min_dpi: Number($('min-dpi').value),
    max_tp52: Number($('max-tp52').value), max_dpi: Number($('max-dpi').value) };
  if (selection) selection.settings = settings;
}
function manifest() {
  return { format: 'sap-sailing-calendar', version: 1, ...settings, created_at: new Date().toISOString(),
    sources: galleries?.sources || [], source_discovery: galleries?.source_discovery,
    photos: selection.photos.map(portablePhoto) };
}
function saveDraft() {
  if (selection?.photos.length === 13 && !selection.pending.size) {
    try { savedDraft = JSON.stringify(manifest()); localStorage.setItem(DRAFT, savedDraft); }
    catch { /* Selection download remains available when browser storage is full or disabled. */ }
  }
}
function retainMedia() {
  if (selection && !selection.pending.size) media.retain(new Set([...selection.photos, ...selection.history.values()].map(photo => photo.url)));
}
function download(blob, filename) {
  const url = URL.createObjectURL(blob), link = document.createElement('a');
  link.href = url; link.download = filename; document.body.append(link); link.click(); link.remove();
  // Give the browser time to consume the object URL before releasing it.
  setTimeout(() => URL.revokeObjectURL(url), 60000);
}
function showSources() {
  $('source-summary').textContent = t('sourceSummary', { photos: galleries.candidates.length.toLocaleString(getLocale()), sources: galleries.sources.length });
  $('source-list').replaceChildren(...galleries.sources.map(source => {
    const item = document.createElement('li');
    item.textContent = `${new URL(source.url).hostname}: ${source.status === 'unavailable' ? t('unavailable', { error: source.error }) : t('candidates', { count: source.candidates.toLocaleString(getLocale()) })}${source.regattas_error ? ' — ' + t('classUnavailable') : ''}`;
    if (source.status !== 'ok') item.className = 'error';
    return item;
  }));
  $('discovery-warning').hidden = galleries.source_discovery.status === 'ok';
  $('discovery-warning').textContent = t('discoveryWarning', { error: galleries.source_discovery.error || '' });
}
async function discover(refresh = false) {
  const result = await loadGalleries({ refresh, progress: status });
  galleries = result;
  if (selection) selection.candidates = galleries.candidates;
  showSources();
}
async function generate() {
  busy = true; syncControls();
  const previous = selection;
  try {
    readSettings();
    if (!galleries) await discover();
    selection = new Selection(galleries.candidates, settings, photo => media.photo(photo));
    errors.clear(); crops.clear(); draw();
    await selection.fill(count => { status(t('selecting', { count })); draw(); retainMedia(); });
    saveDraft(); status(t('ready'));
  } catch (error) {
    if (previous) selection = previous;
    status(error.message, true);
  } finally { busy = false; draw(); retainMedia(); }
}
async function replace(index) {
  errors.delete(index);
  const promise = selection.replace(index);
  drawCard(index);
  status(t('replacing', { count: selection.pending.size }));
  try { await promise; }
  catch (error) { errors.set(index, error.message); }
  finally {
    drawCard(index); saveDraft(); retainMedia();
    status(selection.pending.size ? t('replacing', { count: selection.pending.size })
      : t(errors.size ? 'replacementFailed' : 'updated'), errors.size > 0);
  }
}
async function importSelection(value) {
  busy = true; syncControls();
  try {
    const imported = validateManifest(value), photos = [];
    for (const photo of imported.photos) {
      status(t('loading', { count: photos.length + 1 }));
      photos.push({ ...photo, ...await media.photo(photo) });
    }
    settings = imported.settings;
    selection = new Selection(galleries?.candidates || [], settings, photo => media.photo(photo));
    selection.photos = photos;
    photos.forEach(photo => selection.seen.add(photo.url));
    errors.clear(); crops.clear(); writeSettings(); saveDraft(); draw();
    if (!galleries) await discover();
    status(t('restored'));
  } catch (error) { status(error.message, true); }
  finally { busy = false; draw(); retainMedia(); }
}
$('settings').addEventListener('submit', event => { event.preventDefault(); if (!busy && !selection?.pending.size) void generate(); });
$('settings').addEventListener('change', () => {
  if (!busy && !selection?.pending.size) {
    try { readSettings(); draw(); saveDraft(); }
    catch (error) { status(error.message, true); }
  }
});
$('shuffle').addEventListener('click', () => { $('seed').value = crypto.randomUUID().slice(0, 12); void generate(); });
$('refresh').addEventListener('click', async () => {
  busy = true; syncControls();
  try { await discover(true); status(t('refreshed')); }
  catch (error) { status(error.message, true); }
  finally { busy = false; syncControls(); }
});
$('export').addEventListener('click', async () => {
  busy = true; syncControls();
  try {
    const pdf = await createPDF(selection.photos, settings, media, status);
    download(pdf, `sap-sailing-${settings.year}.pdf`); saveDraft();
    status(t('pdfReady'));
  } catch (error) { status(error.message, true); }
  finally { busy = false; syncControls(); }
});
$('save').addEventListener('click', () => download(new Blob([JSON.stringify(manifest(), null, 2) + '\n'], { type: 'application/json' }), `sap-sailing-${settings.year}.manifest.json`));
$('import').addEventListener('click', () => $('manifest-file').click());
$('manifest-file').addEventListener('change', async event => {
  const file = event.target.files[0];
  if (file) {
    try { await importSelection(JSON.parse(await file.text())); }
    catch (error) { status(t('readFailed', { error: error.message }), true); }
    event.target.value = '';
  }
});
$('restore').addEventListener('click', () => { if (savedDraft) void importSelection(JSON.parse(savedDraft)); });
$('grid').addEventListener('click', event => {
  const button = event.target.closest('button');
  if (button && !button.disabled && !busy) {
    const index = Number(button.dataset.index), action = button.dataset.action;
    if (action === 'replace') void replace(index);
    else if (action === 'crop') {
      if (crops.has(index)) crops.delete(index); else crops.add(index);
      $('crop-' + index).hidden = !crops.has(index);
    } else {
      try {
        if (action === 'undo') selection.undo(index);
        else selection.swap(index, index + (action === 'left' ? -1 : 1));
        errors.clear(); draw(); saveDraft();
      } catch (error) { status(error.message, true); }
    }
  }
});
$('grid').addEventListener('input', event => {
  const input = event.target;
  if (input.matches('input[type=range]') && !input.disabled) {
    const index = Number(input.dataset.index), photo = selection.photos[index];
    photo.crop_focus[Number(input.dataset.axis)] = Number(input.value);
    $('card-' + index).querySelector('.photo').style.objectPosition = position(photo, settings);
    saveDraft();
  }
});
async function start() {
  for (const id of ['language', 'ui-language']) {
    $(id).replaceChildren(...Object.entries(LOCALES).map(([code, name]) => new Option(name, code)));
  }
  syncControls();
  try {
    let savedLanguage;
    try { savedLanguage = localStorage.getItem(UI_LANGUAGE); } catch { /* Storage is optional. */ }
    await setLocale(preferredLocale([new URL(location.href).searchParams.get('locale'), savedLanguage, ...navigator.languages]));
    settings.language = getLocale();
    $('ui-language').value = getLocale(); translatePage(); writeSettings(); draw(); status(t('opening'));
    try { savedDraft = localStorage.getItem(DRAFT); if (savedDraft) validateManifest(JSON.parse(savedDraft)); }
    catch { savedDraft = undefined; }
    if (['127.0.0.1', 'localhost', '[::1]'].includes(location.hostname)) {
      const response = await fetch('dev-config.json');
      if (response.ok) {
        const config = await response.json();
        if (config.relay) {
          configureTransport(config.relay);
          $('local-notice').hidden = false;
          $('local-notice').textContent = t('localNotice');
        }
      }
    }
    assets = await loadResources();
    await document.fonts.ready;
    if (savedDraft) {
      await discover();
      busy = false; status(t('draftAvailable')); syncControls();
    } else await generate();
  } catch (error) { busy = false; status(error.message, true); syncControls(); }
}
$('ui-language').addEventListener('change', async () => {
  busy = true; syncControls();
  try {
    await setLocale($('ui-language').value);
    try { localStorage.setItem(UI_LANGUAGE, getLocale()); } catch { /* Storage is optional. */ }
    translatePage(); $('local-notice').textContent = t('localNotice');
    if (galleries) showSources();
    status(t(errors.size ? 'replacementFailed' : selection?.photos.length === 13 ? 'ready' : savedDraft ? 'draftAvailable' : 'newSelection'), errors.size > 0);
  } catch (error) { $('ui-language').value = getLocale(); status(error.message, true); }
  finally { busy = false; draw(); }
});
void start();
