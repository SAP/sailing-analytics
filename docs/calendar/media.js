// SPDX-License-Identifier: Apache-2.0
import { fetchBytes } from './sources.js';
import { cropBox } from './layout.js';
import { effectiveDpi } from './selection.js';
import { t } from './i18n.js';

function canvas(width, height) {
  const element = document.createElement('canvas');
  element.width = Math.round(width); element.height = Math.round(height);
  return element;
}
function toBlob(element, quality = 0.94) {
  return new Promise((resolve, reject) => element.toBlob(blob => blob ? resolve(blob) : reject(new Error(t('encodeFailed'))), 'image/jpeg', quality));
}
function differenceHash(bitmap) {
  const small = canvas(9, 8), context = small.getContext('2d', { willReadFrequently: true });
  context.drawImage(bitmap, 0, 0, 9, 8);
  const pixels = context.getImageData(0, 0, 9, 8).data;
  const grey = i => pixels[i] * 0.299 + pixels[i + 1] * 0.587 + pixels[i + 2] * 0.114;
  let hash = 0n;
  for (let y = 0; y < 8; y++) for (let x = 0; x < 8; x++) {
    const i = (y * 9 + x) * 4;
    hash = (hash << 1n) | BigInt(grey(i) > grey(i + 4));
  }
  return hash.toString(16).padStart(16, '0');
}

export class MediaStore {
  constructor() { this.entries = new Map(); this.inflight = new Map(); }
  async get(url) {
    if (!this.entries.has(url) && !this.inflight.has(url)) {
      this.inflight.set(url, this.load(url));
    }
    let entry = this.entries.get(url);
    if (!entry) {
      try { entry = await this.inflight.get(url); }
      finally { this.inflight.delete(url); }
    }
    return entry;
  }
  async load(url) {
    const response = await fetchBytes(url), blob = await response.blob();
    if (blob.size > 100 * 1024 * 1024) throw new Error(t('tooLarge'));
    const bitmap = await createImageBitmap(blob, { imageOrientation: 'from-image' });
    let entry;
    try {
      const digest = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
      const sha256 = Array.from(new Uint8Array(digest), n => n.toString(16).padStart(2, '0')).join('');
      const scale = Math.min(1, 1400 / Math.max(bitmap.width, bitmap.height));
      const preview = canvas(bitmap.width * scale, bitmap.height * scale);
      preview.getContext('2d').drawImage(bitmap, 0, 0, preview.width, preview.height);
      entry = { blob, width: bitmap.width, height: bitmap.height, sha256, difference_hash: differenceHash(bitmap),
        preview_url: URL.createObjectURL(await toBlob(preview, 0.87)) };
      this.entries.set(url, entry);
      preview.width = preview.height = 1;
    } finally { bitmap.close(); }
    return entry;
  }
  async photo(photo) {
    const entry = await this.get(photo.url);
    if (photo.sha256 && photo.sha256 !== entry.sha256) throw new Error(t('photoChanged', { event: photo.event }));
    const { blob, ...metadata } = entry;
    return { ...metadata, effective_dpi: Math.round(effectiveDpi(entry) * 10) / 10 };
  }
  retain(urls) {
    for (const [url, entry] of this.entries) if (!urls.has(url)) {
      URL.revokeObjectURL(entry.preview_url); this.entries.delete(url);
    }
  }
  async jpeg(photo, pageMM, maxDpi) {
    const entry = await this.get(photo.url);
    if (entry.sha256 !== photo.sha256) throw new Error(t('photoChanged', { event: photo.event }));
    const bitmap = await createImageBitmap(entry.blob, { imageOrientation: 'from-image' });
    let result;
    try {
      const crop = cropBox(bitmap.width, bitmap.height, pageMM[0] / pageMM[1], photo.crop_focus);
      const scale = Math.min(1, pageMM[0] / 25.4 * maxDpi / crop.width, pageMM[1] / 25.4 * maxDpi / crop.height);
      const image = canvas(crop.width * scale, crop.height * scale), context = image.getContext('2d');
      context.fillStyle = '#fff'; context.fillRect(0, 0, image.width, image.height);
      context.drawImage(bitmap, crop.x, crop.y, crop.width, crop.height, 0, 0, image.width, image.height);
      result = new Uint8Array(await (await toBlob(image)).arrayBuffer());
      image.width = image.height = 1;
    } finally { bitmap.close(); }
    return result;
  }
}
