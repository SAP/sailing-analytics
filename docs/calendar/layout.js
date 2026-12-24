// SPDX-License-Identifier: Apache-2.0
import { labelBreaks } from './hyphenation.js';
import { MONTHS } from './locales.js';
export { MONTHS } from './locales.js';
export const MM = 72 / 25.4;
export const BLUE = '#008fcc';
export const INK = '#252f37';
export const PAGE = [420, 297];
// page_mm is the finished trim size; bleed_mm extends every edge equally.
// Use the expanded size for photo cropping and resolution, never for scaling text.
export function printSize(settings) {
  return settings.page_mm.map(length => length + 2 * (settings.bleed_mm ?? 0));
}
export const LAYOUT = (() => {
  const width = 420 * MM, height = 297 * MM, panelHeight = 53, margin = 35;
  const logoWidth = panelHeight * 24 / 11.872, slant = panelHeight * 11.87 / 11.872;
  const gap = 28, edge = 3, qrWidth = 164;
  const barX = margin + logoWidth - slant + gap * Math.hypot(1, slant / panelHeight);
  const barRight = width - margin - qrWidth - gap - edge;
  return { width, height, panelHeight, margin, logoWidth, slant, gap, edge, qrWidth,
    barX, barRight, qrX: barRight + edge + gap, y: height - margin - panelHeight };
})();

export function monthDays(year, month) {
  const end = new Date(0);
  end.setUTCFullYear(year, month, 0);
  return Array.from({ length: end.getUTCDate() }, (_, index) => {
    const date = new Date(0);
    date.setUTCFullYear(year, month - 1, index + 1);
    return { text: String(index + 1), bold: date.getUTCDay() === 0 };
  });
}

export function wrapLabel(text, width, measure, size = 9, maxLines = 3) {
  const label = labelBreaks(text), lines = [];
  let start = 0;
  while (start < label.text.length && lines.length < maxLines) {
    const remaining = label.text.slice(start);
    if (measure(remaining, size) <= width) {
      lines.push(remaining);
      start = label.text.length;
    } else {
      const fitting = label.opportunities.filter(point => point.end > start && point.end < label.text.length
        && measure(label.text.slice(start, point.end) + point.suffix, size) <= width);
      // Prefer whole words; only split a word that cannot fit on an empty line.
      const cut = fitting.filter(point => point.wordBoundary).at(-1) || fitting.at(-1);
      if (cut && lines.length < maxLines - 1) {
        lines.push(label.text.slice(start, cut.end) + cut.suffix);
        start = cut.next;
      } else {
        // The final line is a truncation, not a hyphenated continuation. Keep
        // Unicode graphemes intact and reserve the ellipsis in the width budget.
        const chars = Array.from(new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(remaining), item => item.segment);
        while (chars.length && measure(chars.join('').trimEnd() + '…', size) > width) chars.pop();
        lines.push(measure('…', size) <= width ? chars.join('').trimEnd() + '…' : '');
        start = label.text.length;
      }
    }
  }
  return lines;
}

export function cropBox(width, height, aspect, focus = [0.5, 0.5]) {
  if (focus.length !== 2 || !focus.every(value => Number.isFinite(value) && value >= 0 && value <= 1)) {
    throw new Error('Crop focus must contain two values between zero and one.');
  }
  const w = Math.min(width, height * aspect), h = Math.min(height, width / aspect);
  return { x: Math.min(Math.max(focus[0] * width - w / 2, 0), width - w),
    y: Math.min(Math.max(focus[1] * height - h / 2, 0), height - h), width: w, height: h };
}

// A shared scene keeps browser previews and PDF text placement identical.
// Coordinates are A3 design points, measured from the page's top-left corner.
export function scene(photo, index, settings, fonts) {
  const l = LAYOUT, operations = [];
  const measure = (text, size, bold = false) => fonts[bold ? 'bold' : 'regular'].widthOfTextAtSize(text, size);
  const rect = (x, y, width, height, color, opacity = 1) => operations.push({ type: 'rect', x, y, width, height, color, opacity });
  const text = (value, x, y, size, color = INK, bold = false) => operations.push({ type: 'text', text: value, x, y, size, color, bold });
  if (index === 0) {
    operations.push({ type: 'logo', x: l.margin, y: l.margin, width: 142, opacity: settings.opacity });
    const title = 'SAP Sailing';
    text(title, l.width - l.margin - measure(title, 27), l.margin + 27, 27, '#ffffff');
  } else {
    operations.push({ type: 'logo', x: l.margin, y: l.y, width: l.logoWidth, opacity: settings.opacity });
    operations.push({ type: 'path', path: `M${l.barX} ${l.y + l.panelHeight}L${l.barX + l.slant} ${l.y}H${l.barRight}V${l.y + l.panelHeight}Z`, color: '#ffffff', opacity: settings.opacity });
    rect(l.barRight, l.y, l.edge, l.panelHeight, BLUE);
    rect(l.qrX, l.y, l.qrWidth, l.panelHeight, '#ffffff', settings.opacity);
    const title = `${MONTHS[settings.language][index - 1].toLocaleUpperCase(settings.language)} ${settings.year}`;
    const titleFont = ['zh', 'ja'].includes(settings.language) ? 'months' : 'regular';
    operations.push({ type: 'text', text: title, x: l.barRight - 12 - fonts[titleFont].widthOfTextAtSize(title, 15),
      y: l.y + 19, size: 15, color: INK, bold: false, font: titleFont });
    const dates = monthDays(settings.year, index), start = l.barX + 40, end = l.barRight - 12;
    const widths = dates.map(day => measure(day.text, 15, day.bold));
    const gap = (end - start - widths.reduce((sum, width) => sum + width, 0)) / (dates.length - 1);
    let x = start;
    dates.forEach((day, i) => {
      text(day.text, x, l.y + 43, 15, day.bold ? BLUE : INK, day.bold);
      x += widths[i] + gap;
    });
    const lines = wrapLabel(photo.event, l.qrWidth - l.panelHeight - 12, measure);
    const ascent = fonts.regular.heightAtSize(9, { descender: false });
    lines.forEach((line, i) => text(line, l.qrX + l.panelHeight + 6, l.y + 6 + ascent + i * 9 * 1.16, 9));
    text('sapsailing.com', l.qrX + l.panelHeight + 6,
      l.y + 7 + lines.length * 9 * 1.16 + fonts.regular.heightAtSize(7, { descender: false }), 7, BLUE);
    operations.push({ type: 'qr', url: photo.event_url, x: l.qrX, y: l.y, size: l.panelHeight });
    operations.push({ type: 'link', url: photo.event_url, x: l.qrX, y: l.y, width: l.qrWidth, height: l.panelHeight });
    if (photo.credit) {
      const credit = /^(©|Copyright|Photo)/u.test(photo.credit) ? photo.credit : `© ${photo.credit}`;
      const size = Math.min(6.5, 6.5 * (l.barRight - l.barX - 8) / measure(credit, 6.5));
      const width = measure(credit, size);
      rect(l.barRight - width - 8, l.y - 16, width + 8, 12, '#000000', 0.35);
      text(credit, l.barRight - width - 4, l.y - 7, size, '#ffffff');
    }
  }
  return operations;
}
