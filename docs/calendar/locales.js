// SPDX-License-Identifier: Apache-2.0
// Keep in sync with SailingLocalesAllPermutations.gwt.xml.
export const LOCALES = {
  en: 'English', de: 'Deutsch', zh: '中文', ru: 'Русский', ja: '日本語', es: 'Español',
  fr: 'Français', pt: 'Português', it: 'Italiano', da: 'Dansk', sl: 'Slovenščina', cs: 'Čeština',
};
export function supportedLocale(value) {
  const base = String(value || '').toLowerCase().replaceAll('_', '-').split('-')[0];
  return Object.hasOwn(LOCALES, base) ? base : undefined;
}
export const MONTHS = Object.fromEntries(Object.keys(LOCALES).map(locale => {
  const formatter = new Intl.DateTimeFormat(locale, { month: 'long', timeZone: 'UTC', calendar: 'gregory' });
  return [locale, Array.from({ length: 12 }, (_, month) => formatter.format(new Date(Date.UTC(2024, month, 1))))];
}));
