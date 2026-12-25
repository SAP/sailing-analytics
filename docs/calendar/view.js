// SPDX-License-Identifier: Apache-2.0
import { LAYOUT, MM, MONTHS, cropBox, printSize, scene } from './layout.js';
import { effectiveDpi } from './selection.js';
import { qrPath } from './pdf.js';
import { t } from './i18n.js';
export const escapeHTML = value => String(value ?? '').replace(/[&<>"']/gu, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[char]));
export function overlay(photo, index, settings, assets) {
  const elements = scene(photo, index, settings, assets.fonts).map(op => {
    let element = '';
    if (op.type === 'rect') element = `<rect x="${op.x}" y="${op.y}" width="${op.width}" height="${op.height}" fill="${op.color}" opacity="${op.opacity}"/>`;
    else if (op.type === 'path') element = `<path d="${op.path}" fill="${op.color}" opacity="${op.opacity}"/>`;
    else if (op.type === 'text') element = `<text x="${op.x}" y="${op.y}" ${op.font === 'months' ? 'font-family="CalendarMonths"' : ''} font-size="${op.size}" font-weight="${op.bold ? 700 : 400}" fill="${op.color}">${escapeHTML(op.text)}</text>`;
    else if (op.type === 'logo') element = `<g transform="translate(${op.x} ${op.y}) scale(${op.width / 24}) translate(0 -6.064)" opacity="${op.opacity}"><path d="${assets.logo}" fill="white"/></g>`;
    else if (op.type === 'qr') element = `<path class="qr-code" d="${qrPath(op.url, op.x, op.y, op.size)}" fill="black"/>`;
    return element;
  }).join('');
  const scale = settings.page_mm[0] * MM / LAYOUT.width, bleed = (settings.bleed_mm ?? 0) * MM / scale;
  const [width, height] = printSize(settings).map(length => length * MM / scale);
  const trim = bleed ? `<rect class="trim-guide" x="${bleed}" y="${bleed}" width="${width - 2 * bleed}" height="${height - 2 * bleed}"/>` : '';
  return `<svg class="furniture" viewBox="0 0 ${width} ${height}" aria-hidden="true"><g transform="translate(${bleed} ${bleed})">${elements}</g>${trim}</svg>`;
}
export function position(photo, settings) {
  const [width, height] = printSize(settings), crop = cropBox(photo.width, photo.height, width / height, photo.crop_focus);
  return `${photo.width === crop.width ? 50 : crop.x / (photo.width - crop.width) * 100}% ${photo.height === crop.height ? 50 : crop.y / (photo.height - crop.height) * 100}%`;
}
export function cardHTML(photo, index, settings, assets, { pending, history, errors, crops }) {
  const name = index ? MONTHS[settings.language][index - 1] : t('cover');
  const text = (key, values) => escapeHTML(t(key, values));
  const basis = { 'image metadata': 'classImage', 'single-class event': 'classSingle', 'event classes; image class unconfirmed': 'classUnconfirmed' }[photo.class_basis];
  const loading = pending.has(index), error = errors.get(index);
  const pageMM = printSize(settings);
  return `<article class="card" id="card-${index}">
    <div class="card-title"><h2>${name} ${settings.year}</h2><span>${index + 1} / 13</span></div>
    <button class="page ${index === 0 ? 'cover' : ''}" style="aspect-ratio:${pageMM[0]} / ${pageMM[1]}" data-action="replace" data-index="${index}"
       aria-label="${text('replace', { name })}" aria-busy="${loading}" ${loading ? 'disabled' : ''}>
      <img class="photo" src="${escapeHTML(photo.preview_url)}" alt="${escapeHTML(photo.event)}" style="object-position:${position(photo, settings)}">
      ${overlay(photo, index, settings, assets)}
       <span class="hint"><span>${text(loading ? 'finding' : 'replaceHint')}</span></span>
    </button>
    ${error ? `<p class="replacement-error" role="alert">${escapeHTML(error)}</p>` : ''}
    <div class="details"><a class="event" href="${escapeHTML(photo.event_url)}" target="_blank" rel="noopener">${escapeHTML(photo.event)} ↗</a>
       <p class="meta">${photo.event_year} · ${escapeHTML(photo.classes.join(', ') || t('classUnknown'))} · ${Math.round(effectiveDpi(photo, pageMM))} dpi</p>
       <p class="meta">${escapeHTML(new URL(photo.source).hostname)} · ${basis ? text(basis) : escapeHTML(photo.class_basis)}</p>
      ${photo.credit ? `<p class="credit">${escapeHTML(photo.credit)}</p>` : ''}
       <div class="actions"><button data-action="crop" data-index="${index}">${text('crop')}</button>
         <button data-action="undo" data-index="${index}" ${history.has(index) ? '' : 'hidden'}>${text('undo')}</button>
         ${index > 0 ? `<button data-action="left" data-index="${index}" aria-label="${text('previous', { name })}">←</button>` : ''}
         ${index < 12 ? `<button data-action="right" data-index="${index}" aria-label="${text('next', { name })}">→</button>` : ''}
      </div>
      <div class="crop" id="crop-${index}" ${crops.has(index) ? '' : 'hidden'}>
         <label>${text('horizontal')} <input type="range" aria-label="${text('horizontalFocus', { name })}" min="0" max="1" step="0.01" value="${photo.crop_focus[0]}" data-index="${index}" data-axis="0"></label>
         <label>${text('vertical')} <input type="range" aria-label="${text('verticalFocus', { name })}" min="0" max="1" step="0.01" value="${photo.crop_focus[1]}" data-index="${index}" data-axis="1"></label>
      </div>
    </div></article>`;
}
