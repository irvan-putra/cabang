#!/usr/bin/env node
// Measures what the site's own scripts execute in a real browser.
//
//     node tools/coverage.mjs
//
// Serves the repository root over http, loads index.html in headless Chrome,
// opens the demo data, collapses and expands the tree, opens the topics panel,
// then prints the ranges V8 executed in the page's own scripts. Exits non-zero
// when a check fails, so a run that breaks the page is red.
//
// Needs Node 22 or newer (the CDP client is the global WebSocket) and a
// Chrome/Chromium binary (CHROME_PATH overrides the search).

import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { dirname, extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const { collect } = require('./v8-coverage.cjs');

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.png': 'image/png',
};

const server = createServer(async (request, response) => {
  const path = normalize(decodeURIComponent(new URL(request.url, 'http://x').pathname));
  const file = join(ROOT, path === '/' ? 'index.html' : path);
  try {
    const body = await readFile(file);
    response.writeHead(200, { 'content-type': TYPES[extname(file)] || 'application/octet-stream' });
    response.end(body);
  } catch {
    response.writeHead(404);
    response.end('not found');
  }
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const base = `http://127.0.0.1:${server.address().port}/index.html`;

const checks = [];
function check(name, ok, detail) {
  checks.push({ name, ok, detail });
}

async function evaluate(cdp, sessionId, expression) {
  const result = await cdp.send(
    'Runtime.evaluate',
    { expression, returnByValue: true, awaitPromise: true },
    sessionId
  );
  if (result.exceptionDetails) {
    throw new Error(result.exceptionDetails.exception?.description || result.exceptionDetails.text);
  }
  return result.result.value;
}

async function waitFor(cdp, sessionId, sleep, expression, done, tries = 200) {
  let value = '';
  for (let i = 0; i < tries; i += 1) {
    value = await evaluate(cdp, sessionId, expression);
    if (done(value)) return value;
    await sleep(100);
  }
  return value;
}

let result;
try {
  result = await collect({
    url: base,
    settleMs: 300,
    setup: async ({ cdp, sessionId, sleep }) => {
      const first = await evaluate(cdp, sessionId, 'document.getElementById("main").textContent');
      check(
        'the page starts on the synthetic demo data',
        first.includes('synthetic'),
        first.slice(0, 60)
      );

      await evaluate(cdp, sessionId, 'document.getElementById("demo").click()');
      const stats = await waitFor(
        cdp,
        sessionId,
        sleep,
        'document.getElementById("stats").textContent',
        (v) => v.includes('messages:')
      );
      check('the demo export is read and counted', /^\d+ messages: \d+ real replies/.test(stats), stats);

      const nodes = await evaluate(cdp, sessionId, 'document.querySelectorAll("#main *").length');
      check('the tree renders nodes', nodes > 20, String(nodes));

      await evaluate(cdp, sessionId, 'document.getElementById("all").click()');
      const collapsed = await evaluate(cdp, sessionId, 'document.querySelectorAll("#main *").length');
      check('collapse all hides branches', collapsed < nodes, `${collapsed} of ${nodes}`);

      await evaluate(cdp, sessionId, 'document.getElementById("exp").click()');
      const expanded = await evaluate(cdp, sessionId, 'document.querySelectorAll("#main *").length');
      check('expand all brings them back', expanded === nodes, `${expanded} of ${nodes}`);

      await evaluate(cdp, sessionId, 'document.getElementById("topics").click()');
      const panel = await evaluate(
        cdp,
        sessionId,
        'JSON.stringify([document.getElementById("panel").hidden, document.getElementById("panel").textContent.length])'
      );
      const [hidden, length] = JSON.parse(panel);
      check('the topics panel opens with content', hidden === false && length > 50, panel);
    },
  });
} finally {
  server.close();
}

for (const { name, ok, detail } of checks) {
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${ok ? '' : ' :: got ' + detail}`);
}

const totals = new Map();
for (const entry of result.scripts) {
  if (!entry.url) continue;
  let covered = 0;
  let total = 0;
  for (const fn of entry.functions) {
    for (const range of fn.ranges) {
      total += 1;
      if (range.count > 0) covered += 1;
    }
  }
  const previous = totals.get(entry.url) || { covered: 0, total: 0 };
  totals.set(entry.url, { covered: previous.covered + covered, total: previous.total + total });
}
const files = [...totals.entries()]
  .map(([url, counts]) => ({ url, ...counts }))
  .sort((a, b) => a.url.localeCompare(b.url));
const covered = files.reduce((n, f) => n + f.covered, 0);
const total = files.reduce((n, f) => n + f.total, 0);
console.log(`browser coverage (cabang): ${files.length} scripts, ranges ${covered}/${total}`);
for (const f of files) console.log(`  ${new URL(f.url).pathname} ${f.covered}/${f.total}`);
for (const error of result.consoleErrors) console.error(`page error: ${error}`);

process.exit(checks.every((c) => c.ok) ? 0 : 1);
