// SPDX-License-Identifier: Apache-2.0
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { build, version as esbuildVersion } from 'esbuild';
const root = new URL('./', import.meta.url);
const destination = new URL('../../docs/calendar/vendor/', root);
const reviewed = JSON.parse(await readFile(new URL('vendor-components.json', root)));
const lock = JSON.parse(await readFile(new URL('package-lock.json', root)));
const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
const json = value => JSON.stringify(value, null, 2) + '\n';
const cleanNotice = text => text.replaceAll('\r\n', '\n').replace(/[\t ]+$/gmu, '').trimEnd() + '\n';
const nameOf = path => path.split('node_modules/').at(-1).split('/').slice(0, path.split('node_modules/').at(-1).startsWith('@') ? 2 : 1).join('/');
const noticeName = name => `licenses/${name.replaceAll('/', '-')}.txt`;
const escape = text => text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;');
const records = [], components = new Map();
await mkdir(new URL('licenses/', destination), { recursive: true });
// Supplementary upstream notices are checked in, so ordinary vendoring is offline.
const supplements = JSON.parse(await readFile(new URL('notice-provenance.json', destination)));
for (const record of supplements) {
  if (sha256(await readFile(new URL(record.file, destination))) !== record.sha256) throw new Error(`Changed upstream notice: ${record.file}`);
}
async function component(name) {
  if (!components.has(name)) {
    const metadata = JSON.parse(await readFile(new URL(`node_modules/${name}/package.json`, root)));
    const review = reviewed[name], resolved = lock.packages[`node_modules/${name}`];
    if (!review || metadata.version !== review.version || resolved.version !== review.version) throw new Error(`Review new component/version: ${name}@${metadata.version}`);
    const texts = [];
    for (const file of review.notices) texts.push(`--- ${name}/${file} ---\n${await readFile(new URL(`node_modules/${name}/${file}`, root), 'utf8')}`);
    if (review.declaredMIT) {
      if (metadata.license !== 'MIT') throw new Error(`Changed license declaration: ${name}`);
      texts.push(`The ${name}@${metadata.version} npm package.json declares MIT; author: ${metadata.author}.\nThe archive omits a standalone license. The following is the declared MIT license text,\nnot a claim that an upstream LICENSE file was present.\n\n${await readFile(new URL('../../LICENSES/MIT.txt', root), 'utf8')}`);
    }
    for (const file of review.supplements || []) texts.push(`--- ${file} ---\n${await readFile(new URL(`licenses/${file}`, destination), 'utf8')}`);
    const record = { name, version: metadata.version, license: review.license, copyright: review.copyright,
      source: resolved.resolved, integrity: resolved.integrity, notice: noticeName(name), noticeInputs: review };
    components.set(name, record);
    await writeFile(new URL(record.notice, destination), cleanNotice(texts.join('\n\n')));
  }
  return components.get(name);
}
async function bundle(entry, file, globalName) {
  const result = await build({ absWorkingDir: fileURLToPath(root), entryPoints: [entry], bundle: true,
    format: 'iife', globalName, platform: 'browser', target: 'es2022', minify: true, legalComments: 'inline',
    // Keep PDF syntax whitespace escaped inside strings instead of literal line endings.
    supported: { 'template-literal': false },
    metafile: true, write: false, banner: { js: `/* Built by scripts/calendar/vendor.mjs. See ${file}.LICENSE and ../THIRD_PARTY.md.\nAdobe AFM data in pdf-lib was converted to compressed JSON upstream; this bundle is minified. */` } });
  const inputs = [], names = new Set();
  for (const path of Object.keys(result.metafile.inputs).sort()) {
    const name = nameOf(path);
    if (!path.startsWith(`node_modules/${name}/`)) throw new Error(`Review nested dependency: ${path}`);
    await component(name);
    names.add(name);
    inputs.push({ file: path, sha256: sha256(await readFile(new URL(path, root))) });
  }
  // These module-only upstream builds externalize their dependencies. Retain their
  // original source map inventory too, and reject newly hidden npm dependencies.
  const upstreamSources = [];
  for (const path of ['node_modules/fontkit/dist/browser-module.mjs', 'node_modules/unicode-properties/dist/module.mjs']) {
    if (inputs.some(input => input.file === path)) {
      const bytes = await readFile(new URL(`${path}.map`, root));
      const map = JSON.parse(bytes);
      if (map.sources.some(source => source.includes('node_modules/'))) throw new Error(`Review embedded dependencies in ${path}`);
      upstreamSources.push({ file: `${path}.map`, sha256: sha256(bytes), sources: map.sources.map((source, index) => ({ file: source, sha256: sha256(map.sourcesContent[index]) })) });
    }
  }
  // Brotli's decoder carries Apache notices although its npm metadata says MIT.
  if (names.has('brotli')) {
    const headers = [];
    for (const input of inputs.filter(input => input.file.startsWith('node_modules/brotli/'))) {
      const text = await readFile(new URL(input.file, root), 'utf8');
      const header = text.match(/^\/\*[\s\S]*?\*\//u)?.[0];
      if (header?.includes('Copyright')) headers.push(`${input.file}\n${header}`);
    }
    const notice = new URL(noticeName('brotli'), destination);
    await writeFile(notice, cleanNotice(`${await readFile(notice, 'utf8')}\n${headers.join('\n\n')}`));
  }
  const license = [...new Set([...names].flatMap(name => reviewed[name].license.split(' AND ')))].sort().join(' AND ');
  const notices = [];
  for (const name of [...names].sort()) notices.push(`===== ${name}@${reviewed[name].version} =====\n${await readFile(new URL(noticeName(name), destination), 'utf8')}`);
  await writeFile(new URL(file, destination), result.outputFiles[0].contents);
  await writeFile(new URL(`${file}.LICENSE`, destination), notices.join('\n'));
  records.push({ file, license, sha256: sha256(result.outputFiles[0].contents), components: [...names].sort(),
    transformation: `esbuild ${esbuildVersion}; browser IIFE, ES2022, minified, template literals lowered; module dependencies resolved by package-lock.json`, inputs, upstreamSources });
}
await bundle('node_modules/pdf-lib/es/index.js', 'pdf-lib.min.js', 'PDFLib');
await bundle('node_modules/fontkit/dist/browser-module.mjs', 'fontkit.min.js', 'fontkit');
for (const [name, source, file, esm, extra, extraLicense] of [
  ['qrcode-generator', 'qrcode.js', 'qrcode.js', false],
  ['hyphen', 'hyphen.js', 'hyphen.js', true],
  ['hyphen', 'patterns/de-1996.js', 'hyphen-de.js', true, 'hyphen-de-1996-upstream.txt', 'MIT'],
  ['hyphen', 'patterns/en-us.js', 'hyphen-en.js', true, 'hyphen-en-us-upstream.txt', 'FSFAP'],
]) {
  const metadata = await component(name);
  const original = await readFile(new URL(`node_modules/${name}/${source}`, root));
  const bytes = esm ? Buffer.from(`// Generated by scripts/calendar/vendor.mjs; see ${file}.LICENSE and ../THIRD_PARTY.md.\nconst module = { exports: {} };\n${original}\nexport default module.exports;\n`) : original;
  const notice = await readFile(new URL(metadata.notice, destination), 'utf8');
  await writeFile(new URL(file, destination), bytes);
  await writeFile(new URL(`${file}.LICENSE`, destination), cleanNotice(notice + (extra ? `\n${await readFile(new URL(`licenses/${extra}`, destination), 'utf8')}` : '')));
  records.push({ name, version: metadata.version, file, license: metadata.license + (extraLicense ? ` AND ${extraLicense}` : ''),
    original_file: source, original_sha256: sha256(original), sha256: sha256(bytes), components: [name],
    transformation: esm ? 'UMD with local CommonJS shim and ES module default export' : 'Unmodified npm source',
    ...(extra ? { supplementaryNotice: `licenses/${extra}` } : {}) });
}
for (const record of components.values()) record.notice_sha256 = sha256(await readFile(new URL(record.notice, destination)));
await writeFile(new URL('provenance.json', destination), json(records));
await writeFile(new URL('components.json', destination), json([...components.values()].sort((a, b) => a.name.localeCompare(b.name, 'en'))));
// Derive REUSE overrides from the same reviewed inventory as the actual bundles.
const reuse = new URL('../../REUSE.toml', root), marker = '# Generated calendar vendor annotations; see scripts/calendar/vendor.mjs';
const endMarker = '# End generated calendar vendor annotations';
const reuseText = await readFile(reuse, 'utf8');
const start = reuseText.indexOf(marker), end = reuseText.indexOf(endMarker);
if (start >= 0 && end < start) throw new Error('Missing end marker for generated REUSE annotations');
const before = start < 0 ? reuseText : reuseText.slice(0, start);
const after = start < 0 ? '' : reuseText.slice(end + endMarker.length);
const annotations = [];
for (const record of records) annotations.push({ files: [`docs/calendar/vendor/${record.file}`, `docs/calendar/vendor/${record.file}.LICENSE`], license: record.license,
  copyright: [...new Set([...record.components.flatMap(name => reviewed[name].copyright), ...supplements.filter(notice => notice.file === record.supplementaryNotice).flatMap(notice => notice.copyright)])] });
for (const record of components.values()) annotations.push({ files: [`docs/calendar/vendor/${record.notice}`], license: record.license, copyright: record.copyright });
for (const record of supplements) annotations.push({ files: [`docs/calendar/vendor/${record.file}`], license: record.license, copyright: record.copyright });
annotations.push({ files: ['docs/calendar/licenses.html'], license: [...new Set(['Apache-2.0', 'Bitstream-Vera', 'CC0-1.0', 'OFL-1.1', ...records.flatMap(record => record.license.split(' AND '))])].sort().join(' AND '),
  copyright: ['SAP SE or an SAP affiliate company and sailing-analytics contributors', 'Bitstream, Inc.; DejaVu changes are in the public domain', 'Adobe', 'Simple Icons contributors', ...new Set(annotations.flatMap(record => record.copyright))] });
await writeFile(reuse, before.trimEnd() + '\n\n' + marker + '\n' + annotations.map(record =>
  `\n[[annotations]]\npath = ${JSON.stringify(record.files)}\nprecedence = "override"\nSPDX-FileCopyrightText = ${JSON.stringify(record.copyright)}\nSPDX-License-Identifier = "${record.license}"\n`).join('') + endMarker + (after || '\n'));
// A directly readable HTML page keeps every notice accessible on a plain static host.
const sections = [];
for (const record of records) sections.push(`<section><h2>${escape(record.file)}</h2><p>${escape(record.license)} · <a href="vendor/${record.file}.LICENSE">Plain text</a></p><pre>${escape(await readFile(new URL(`${record.file}.LICENSE`, destination), 'utf8'))}</pre></section>`);
for (const [file, title] of [['FONT-LICENSE.txt', 'DejaVu Sans'], ['MONTH-FONT-LICENSE.txt', 'Calendar Months (Noto CJK)'], ['LOGO-LICENSE.txt', 'SAP silhouette (Simple Icons)']]) sections.push(`<section><h2>${title}</h2><pre>${escape(await readFile(new URL(`../assets/${file}`, destination), 'utf8'))}</pre></section>`);
await writeFile(new URL('../licenses.html', destination), `<!doctype html>\n<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Calendar studio · Third-party licenses</title><link rel="stylesheet" href="calendar.css"></head>\n<body><main class="licenses"><a href="./">← Calendar studio</a><h1>Third-party licenses</h1><p>Project-authored code is Apache-2.0. Bundled components retain the terms below; these do not relicense the whole project.</p><p><a href="THIRD_PARTY.md">Inventory and attribution</a> · <a href="vendor/components.json">Component versions</a> · <a href="vendor/provenance.json">Bundle inputs and hashes</a></p>${sections.join('\n')}</main></body></html>\n`);
