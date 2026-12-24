// SPDX-License-Identifier: Apache-2.0
import { LAYOUT, MM, printSize, scene } from './layout.js';
import { t } from './i18n.js';
let resources;
const qrCache = new Map();
export async function loadResources() {
  if (!resources) resources = (async () => {
    if (!globalThis.PDFLib || !globalThis.fontkit || !globalThis.qrcode) throw new Error(t('librariesMissing'));
    const files = await Promise.all(['assets/DejaVuSans.ttf', 'assets/DejaVuSans-Bold.ttf', 'assets/sap-white.svg', 'assets/CalendarMonths.ttf'].map(async path => {
      const response = await fetch(new URL(path, import.meta.url));
      if (!response.ok) throw new Error(t('assetMissing', { path }));
      return response;
    }));
    const regular = await files[0].arrayBuffer(), bold = await files[1].arrayBuffer(), months = await files[3].arrayBuffer();
    const logo = new DOMParser().parseFromString(await files[2].text(), 'image/svg+xml').querySelector('path').getAttribute('d');
    const document = await PDFLib.PDFDocument.create();
    document.registerFontkit(fontkit);
    const fonts = { regular: await document.embedFont(regular), bold: await document.embedFont(bold), months: await document.embedFont(months) };
    return { regular, bold, months, logo, fonts };
  })();
  return resources;
}
export function qrPath(url, x, y, size) {
  if (!qrCache.has(url)) {
    const code = qrcode(0, 'M');
    code.addData(url, 'Byte'); code.make();
    const count = code.getModuleCount();
    const modules = [];
    for (let row = 0; row < count; row++) for (let column = 0; column < count; column++) {
      if (code.isDark(row, column)) modules.push([column + 4, row + 4]);
    }
    qrCache.set(url, { modules, count: count + 8 });
  }
  const { modules, count } = qrCache.get(url), unit = size / count;
  return modules.map(([column, row]) => `M${x + column * unit} ${y + row * unit}h${unit}v${unit}h-${unit}Z`).join('');
}
export async function prepareDocument(assets) {
  const pdf = await PDFLib.PDFDocument.create();
  pdf.registerFontkit(fontkit);
  // Full fonts avoid pdf-lib/fontkit's sparse subset glyph tables for accented
  // event names. They are embedded once, when the completed document is saved.
  const fonts = { regular: await pdf.embedFont(assets.regular), bold: await pdf.embedFont(assets.bold) };
  if (assets.months) fonts.months = await pdf.embedFont(assets.months);
  return { pdf, fonts };
}
function color(hex) {
  return PDFLib.rgb(...[1, 3, 5].map(start => parseInt(hex.slice(start, start + 2), 16) / 255));
}
export async function createPDF(photos, settings, media, progress) {
  const assets = await loadResources(), { pdf, fonts } = await prepareDocument(assets);
  pdf.setTitle(`SAP Sailing — ${settings.year}`); pdf.setAuthor('SAP Sailing');
  pdf.setSubject(photos.map((photo, i) => `${i + 1}: ${photo.event} — ${photo.credit}`).join(' | '));
  const pageMM = printSize(settings), [width, height] = pageMM.map(length => length * MM);
  const [trimWidth, trimHeight] = settings.page_mm.map(length => length * MM);
  const bleed = (settings.bleed_mm ?? 0) * MM, top = height - bleed, scale = trimWidth / LAYOUT.width;
  for (let index = 0; index < photos.length; index++) {
    progress(t('pdfPage', { count: index + 1, total: photos.length }));
    const photo = photos[index], page = pdf.addPage([width, height]);
    page.setTrimBox(bleed, bleed, trimWidth, trimHeight);
    page.setBleedBox(/* x */ 0, /* y */ 0, width, height);
    const image = await pdf.embedJpg(await media.jpeg(photo, pageMM, settings.max_dpi));
    page.drawImage(image, { x: 0, y: 0, width, height });
    for (const op of scene(photo, index, settings, fonts)) {
      if (op.type === 'rect') page.drawRectangle({ x: bleed + op.x * scale, y: top - (op.y + op.height) * scale,
        width: op.width * scale, height: op.height * scale, color: color(op.color), opacity: op.opacity });
      else if (op.type === 'path') page.drawSvgPath(op.path, { x: bleed, y: top, scale, color: color(op.color), opacity: op.opacity });
      else if (op.type === 'text') page.drawText(op.text, { x: bleed + op.x * scale, y: top - op.y * scale,
        size: op.size * scale, font: fonts[op.font || (op.bold ? 'bold' : 'regular')], color: color(op.color) });
      else if (op.type === 'logo') {
        const logoScale = op.width / 24 * scale;
        page.drawSvgPath(assets.logo, { x: bleed + op.x * scale, y: top - op.y * scale + 6.064 * logoScale,
          scale: logoScale, color: color('#ffffff'), opacity: op.opacity });
      } else if (op.type === 'qr') page.drawSvgPath(qrPath(op.url, op.x, op.y, op.size), { x: bleed, y: top, scale, color: color('#000000') });
      else if (op.type === 'link') {
        const link = pdf.context.obj({ Type: 'Annot', Subtype: 'Link',
          Rect: [bleed + op.x * scale, top - (op.y + op.height) * scale, bleed + (op.x + op.width) * scale, top - op.y * scale],
          Border: [0, 0, 0], A: { S: 'URI', URI: PDFLib.PDFString.of(op.url) } });
        page.node.addAnnot(pdf.context.register(link));
      }
    }
    await image.embed();
    await new Promise(resolve => requestAnimationFrame(resolve));
  }
  return new Blob([await pdf.save()], { type: 'application/pdf' });
}
