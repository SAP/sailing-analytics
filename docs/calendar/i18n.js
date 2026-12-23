// SPDX-License-Identifier: Apache-2.0
import english from './messages/en.js';
import { supportedLocale } from './locales.js';
const bundles = new Map([['en', english]]);
let locale = 'en', messages = english;
export const getLocale = () => locale;
export function preferredLocale(candidates) {
  return candidates.map(supportedLocale).find(Boolean) || 'en';
}
export async function setLocale(value) {
  const requested = supportedLocale(value) || 'en';
  if (!bundles.has(requested)) bundles.set(requested, (await import(`./messages/${requested}.js`)).default);
  messages = bundles.get(requested); locale = requested;
}
export function t(key, values = {}) {
  return (messages[key] || english[key] || key).replace(/\{(\w+)\}/gu, (_, name) => String(values[name] ?? `{${name}}`));
}
export function translatePage(root = document) {
  root.documentElement.lang = locale;
  root.title = `SAP Sailing · ${t('title')}`;
  for (const element of root.querySelectorAll('[data-i18n]')) element.textContent = t(element.dataset.i18n);
  for (const element of root.querySelectorAll('[data-i18n-title]')) element.title = t(element.dataset.i18nTitle);
  for (const element of root.querySelectorAll('[data-i18n-label]')) element.setAttribute('aria-label', t(element.dataset.i18nLabel));
}
