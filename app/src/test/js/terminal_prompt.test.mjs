import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const promptScript = fileURLToPath(
  new URL('../../main/res/raw/terminal_prompt.sh', import.meta.url),
);

function runBash(script, cwd, home) {
  const env = { ...process.env, HOME: home };
  delete env.POCKET_NO_PROMPT;
  const result = spawnSync('bash', ['--noprofile', '--norc', '-c', script, 'bash', promptScript], {
    cwd,
    env,
    encoding: 'utf8',
  });
  assert.equal(result.status, 0, result.stderr);
  return result.stdout;
}

test('terminal prompt respects POCKET_NO_PROMPT before loading', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'pocketchamber-prompt-'));
  try {
    const home = path.join(root, 'home');
    const work = path.join(root, 'project');
    fs.mkdirSync(home);
    fs.mkdirSync(work);
    const output = runBash(
      `
        PS1='CUSTOM> '
        POCKET_NO_PROMPT=1
        source "$1"
        if declare -F __terminal_prompt_update >/dev/null 2>&1; then defined=yes; else defined=no; fi
        printf '%s|%s' "$PS1" "$defined"
      `,
      work,
      home,
    );
    assert.equal(output, 'CUSTOM> |no');
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test('terminal prompt updates the folder prompt when enabled', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'pocketchamber-prompt-'));
  try {
    const home = path.join(root, 'home');
    const work = path.join(root, 'example-project');
    fs.mkdirSync(home);
    fs.mkdirSync(work);
    const output = runBash(
      `
        PS1='CUSTOM> '
        source "$1"
        __terminal_prompt_update
        printf '%s|%s' "$__terminal_prompt_dir" "$PS1"
      `,
      work,
      home,
    );
    const [dir, prompt] = output.split('|');
    assert.equal(dir, 'example-project');
    assert.match(prompt, /__terminal_prompt_dir/);
    assert.match(prompt, /> $/);
    assert.doesNotMatch(prompt, /CUSTOM/);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test('terminal prompt stops overriding PS1 when POCKET_NO_PROMPT is set later', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'pocketchamber-prompt-'));
  try {
    const home = path.join(root, 'home');
    const work = path.join(root, 'example-project');
    fs.mkdirSync(home);
    fs.mkdirSync(work);
    const output = runBash(
      `
        source "$1"
        POCKET_NO_PROMPT=1
        PS1='LATE> '
        __terminal_prompt_update
        printf '%s' "$PS1"
      `,
      work,
      home,
    );
    assert.equal(output, 'LATE> ');
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});
