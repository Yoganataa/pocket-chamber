import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const preloadPath = fileURLToPath(
  new URL('../../main/res/raw/runtime_preload.js', import.meta.url),
);

function runScenario(script) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pocketchamber-preload-'));
  try {
    execFileSync(process.execPath, ['-e', script], {
      env: { ...process.env, PRELOAD_PATH: preloadPath, TEST_DIR: dir },
      stdio: 'pipe',
    });
  } catch (error) {
    const detail = error.stderr?.toString().trim() || error.message;
    throw new Error(`preload scenario failed: ${detail}`);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

test('runtime preload replaces denied hard links with an exclusive copy', () => {
  runScenario(`
    const assert = require('node:assert/strict');
    const fs = require('node:fs');
    const path = require('node:path');
    const dir = process.env.TEST_DIR;
    const source = path.join(dir, 'source.lock');
    const target = path.join(dir, 'target.lock');
    fs.writeFileSync(source, '1234');
    fs.linkSync = () => {
      const error = new Error('Permission denied');
      error.code = 'EACCES';
      throw error;
    };
    require(process.env.PRELOAD_PATH);
    fs.linkSync(source, target);
    assert.equal(fs.readFileSync(target, 'utf8'), '1234');
    fs.writeFileSync(target, '5678');
    assert.equal(fs.readFileSync(source, 'utf8'), '1234');
  `);
});

test('runtime preload still refuses to overwrite an existing destination', () => {
  runScenario(`
    const assert = require('node:assert/strict');
    const fs = require('node:fs');
    const path = require('node:path');
    const dir = process.env.TEST_DIR;
    const source = path.join(dir, 'source.lock');
    const target = path.join(dir, 'target.lock');
    fs.writeFileSync(source, '1234');
    fs.writeFileSync(target, 'existing');
    fs.linkSync = () => {
      const error = new Error('Permission denied');
      error.code = 'EACCES';
      throw error;
    };
    require(process.env.PRELOAD_PATH);
    assert.throws(() => fs.linkSync(source, target), (error) => error.code === 'EEXIST');
    assert.equal(fs.readFileSync(target, 'utf8'), 'existing');
  `);
});

test('runtime preload propagates errors other than denied hard links', () => {
  runScenario(`
    const assert = require('node:assert/strict');
    const fs = require('node:fs');
    const path = require('node:path');
    const dir = process.env.TEST_DIR;
    const source = path.join(dir, 'missing.lock');
    const target = path.join(dir, 'target.lock');
    fs.linkSync = () => {
      const error = new Error('Not found');
      error.code = 'ENOENT';
      throw error;
    };
    require(process.env.PRELOAD_PATH);
    assert.throws(() => fs.linkSync(source, target), (error) => error.code === 'ENOENT');
    assert.equal(fs.existsSync(target), false);
  `);
});
