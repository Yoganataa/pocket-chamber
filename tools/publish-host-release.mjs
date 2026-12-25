#!/usr/bin/env node
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import process from 'node:process';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const TOOL = path.join(ROOT, 'tools', 'update-manifest.mjs');
const PUBLIC_KEY = path.join(ROOT, 'app', 'src', 'main', 'assets', 'update_public_key.pem');
const GRADLE = path.join(ROOT, 'app', 'build.gradle.kts');
const REPO = process.env.GITHUB_REPOSITORY || 'Yoganataa/pocket-chamber';
const DRY_RUN = ['1', 'true', 'yes'].includes(String(process.env.DRY_RUN || '').toLowerCase());
const HOST_VERSION_NAME = /^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$/;
const MAX_CHANGELOG_CHARS = 8000;
const MAX_HOST_ARTIFACT_BYTES = 512 * 1024 * 1024;

function log(message) {
  console.log(message);
}

function fail(message) {
  const error = new Error(message);
  error.userFacing = true;
  throw error;
}

function run(command, args, { cwd = ROOT, env = process.env, timeout = 15 * 60 * 1000 } = {}) {
  try {
    return execFileSync(command, args, {
      cwd,
      env,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
      maxBuffer: 64 * 1024 * 1024,
      timeout,
    });
  } catch (error) {
    const stderr = error.stderr ? String(error.stderr).trim() : '';
    const reason = stderr || error.message || 'command failed';
    throw new Error(`${command} ${args.join(' ')} failed: ${reason}`);
  }
}

function gh(args, options = {}) {
  return run('gh', args, options);
}

function ghJson(endpoint) {
  return JSON.parse(gh(['api', endpoint]));
}

function readProjectVersion() {
  const text = fs.readFileSync(GRADLE, 'utf8');
  const codeMatch = /versionCode\s*=\s*(\d+)/.exec(text);
  const nameMatch = /versionName\s*=\s*"([^"]+)"/.exec(text);
  if (!codeMatch || !nameMatch) {
    fail('Unable to read versionCode and versionName from app/build.gradle.kts.');
  }
  const versionCode = Number(codeMatch[1]);
  const versionName = nameMatch[1];
  if (!Number.isSafeInteger(versionCode) || versionCode < 1 || versionCode > 2147483647) {
    fail(`app/build.gradle.kts has an invalid versionCode: ${codeMatch[1]}`);
  }
  if (!HOST_VERSION_NAME.test(versionName)) {
    fail(`app/build.gradle.kts has an invalid versionName: ${versionName}`);
  }
  return { versionCode, versionName };
}

function findReleaseByTag(tag) {
  try {
    return JSON.parse(gh(['api', `repos/${REPO}/releases/tags/${encodeURIComponent(tag)}`]));
  } catch (error) {
    if (/HTTP 404|Not Found/i.test(error.message || '')) return null;
    throw error;
  }
}

function findTag(tag) {
  try {
    return JSON.parse(gh(['api', `repos/${REPO}/git/ref/tags/${encodeURIComponent(tag)}`]));
  } catch (error) {
    if (/HTTP 404|Not Found/i.test(error.message || '')) return null;
    throw error;
  }
}

function capChangelog(text, releaseUrl) {
  let value = String(text ?? '').replace(/\u0000/g, '').trim();
  if (!value) return '';
  if (value.length > MAX_CHANGELOG_CHARS) {
    const suffix = `\n\nFull release notes: ${releaseUrl}`;
    const budget = Math.max(0, MAX_CHANGELOG_CHARS - suffix.length);
    let cut = value.slice(0, budget);
    const newline = cut.lastIndexOf('\n');
    if (newline > budget * 0.6) cut = cut.slice(0, newline);
    value = `${cut.trimEnd()}${suffix}`;
  }
  if (value.length > MAX_CHANGELOG_CHARS) value = value.slice(0, MAX_CHANGELOG_CHARS).trimEnd();
  value = value.replace(/\u0000/g, '').trim();
  if (!value) fail('The release changelog is empty after trimming.');
  return value;
}

function generateNotes(tag, target) {
  try {
    const body = gh([
      'api',
      '--method',
      'POST',
      `repos/${REPO}/releases/generate-notes`,
      '-f',
      `tag_name=${tag}`,
      '-f',
      `target_commitish=${target}`,
      '--jq',
      '.body',
    ]);
    return String(body).trim();
  } catch (error) {
    log(`warning: could not generate release notes (${error.message}); using default changelog.`);
    return '';
  }
}

async function verifyLiveManifest(asset, command, workDir) {
  const verifyDir = path.join(workDir, 'live');
  fs.mkdirSync(verifyDir, { recursive: true });
  const livePath = path.join(verifyDir, asset);
  let lastError = null;
  for (let attempt = 1; attempt <= 5; attempt++) {
    try {
      const response = await fetch(
        `https://github.com/${REPO}/releases/latest/download/${asset}`,
        {
          redirect: 'follow',
          headers: { 'Cache-Control': 'no-cache' },
          signal: AbortSignal.timeout(30_000),
        },
      );
      if (!response.ok) throw new Error(`HTTP ${response.status}`);
      const bytes = Buffer.from(await response.arrayBuffer());
      fs.writeFileSync(livePath, bytes);
      run('node', [TOOL, command, livePath, PUBLIC_KEY]);
      return;
    } catch (error) {
      lastError = error;
      if (attempt < 5) await new Promise((resolve) => setTimeout(resolve, 3000));
    }
  }
  throw new Error(`Live ${asset} verification failed: ${lastError?.message || 'unknown error'}`);
}

async function main() {
  const { versionCode, versionName } = readProjectVersion();
  const expectedVersion = String(process.env.EXPECTED_VERSION || '').trim().replace(/^v/i, '');
  if (!expectedVersion) fail('EXPECTED_VERSION is required and must match app/build.gradle.kts.');
  if (expectedVersion !== versionName) {
    fail(
      `Refusing to publish ${versionName}: EXPECTED_VERSION is '${expectedVersion}'. ` +
        'Update app/build.gradle.kts or pass the matching version.',
    );
  }

  const tag = `v${versionName}`;
  const artifactName = `pocket-chamber-${versionName}.apk`;
  const artifactUrl = `https://github.com/${REPO}/releases/download/${tag}/${artifactName}`;
  const releaseUrl = `https://github.com/${REPO}/releases/tag/${tag}`;

  const apkSource = path.resolve(
    process.env.HOST_APK_PATH || path.join(ROOT, 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk'),
  );
  if (!fs.existsSync(apkSource)) fail(`Host APK not found: ${apkSource}`);
  const apkBytes = fs.readFileSync(apkSource);
  if (apkBytes.length <= 0 || apkBytes.length > MAX_HOST_ARTIFACT_BYTES) {
    fail(`Host APK has an invalid size: ${apkBytes.length} bytes.`);
  }

  const existingRelease = findReleaseByTag(tag);
  if (existingRelease) {
    if (!DRY_RUN) fail(`Release ${tag} already exists; bump the version before publishing.`);
    log(`Dry run: release ${tag} already exists; continuing without publishing.`);
  }
  const existingTag = existingRelease ? null : findTag(tag);
  if (existingTag) {
    if (!DRY_RUN) fail(`Git tag ${tag} already exists without a release; refusing to reuse it.`);
    log(`Dry run: git tag ${tag} already exists; continuing without publishing.`);
  }

  const signingKey = String(process.env.OPENCHAMBER_UPDATE_SIGNING_KEY || '');
  if (!signingKey.trim()) fail('OPENCHAMBER_UPDATE_SIGNING_KEY is not configured.');

  const latest = ghJson(`repos/${REPO}/releases/latest`);
  if (!latest || !latest.tag_name) fail(`No latest release found for ${REPO}.`);
  const latestAssets = Array.isArray(latest.assets) ? latest.assets : [];
  if (!latestAssets.some((asset) => asset.name === 'openchamber-update.json')) {
    fail(
      `Latest release ${latest.tag_name} is missing openchamber-update.json; ` +
        'run the OpenChamber catalog sync before publishing a host release.',
    );
  }

  const workDir = fs.mkdtempSync(path.join(os.tmpdir(), 'pocket-chamber-host-release-'));
  let keyPath = null;
  let draftCreated = false;
  let published = false;
  try {
    const target = String(process.env.RELEASE_TARGET || '').trim() || run('git', ['rev-parse', 'HEAD']).trim();
    const changelog = capChangelog(
      String(process.env.CHANGELOG || '').trim() || generateNotes(tag, target) || `Pocket Chamber ${versionName} (build ${versionCode}).`,
      releaseUrl,
    );
    const notesPath = path.join(workDir, 'release-notes.md');
    fs.writeFileSync(notesPath, `${changelog}\n`);

    const apkCopy = path.join(workDir, artifactName);
    fs.copyFileSync(apkSource, apkCopy);

    const changelogPath = path.join(workDir, 'changelog.md');
    fs.writeFileSync(changelogPath, changelog);
    const payloadText = run('node', [
      TOOL,
      'host',
      String(versionCode),
      versionName,
      apkCopy,
      artifactUrl,
      '--changelog-file',
      changelogPath,
      '--release-url',
      releaseUrl,
    ]);
    const payloadPath = path.join(workDir, 'host-payload.json');
    fs.writeFileSync(payloadPath, payloadText);

    keyPath = path.join(workDir, 'update-signing-key.pem');
    fs.writeFileSync(keyPath, signingKey.endsWith('\n') ? signingKey : `${signingKey}\n`, { mode: 0o600 });
    const hostManifestPath = path.join(workDir, 'host-update.json');
    run('node', [TOOL, 'host-sign', payloadPath, keyPath, hostManifestPath]);
    const verified = run('node', [TOOL, 'host-verify', hostManifestPath, PUBLIC_KEY]).trim();
    if (verified) log(verified);

    const envelope = JSON.parse(fs.readFileSync(hostManifestPath, 'utf8'));
    const payload = JSON.parse(Buffer.from(envelope.payload, 'base64').toString('utf8'));
    if (payload.versionCode !== versionCode || payload.versionName !== versionName) {
      fail('Signed host manifest version does not match app/build.gradle.kts.');
    }
    const expectedSha = crypto.createHash('sha256').update(apkBytes).digest('hex');
    if (payload.artifact.sha256 !== expectedSha || payload.artifact.sizeBytes !== apkBytes.length) {
      fail('Signed host manifest artifact metadata does not match the APK.');
    }

    const carryDir = path.join(workDir, 'carry');
    fs.mkdirSync(carryDir, { recursive: true });
    const lockAssets = latestAssets
      .map((asset) => asset.name)
      .filter((name) => /^package-lock-.+\.json$/.test(name));
    const carryNames = ['openchamber-update.json', ...lockAssets];
    for (const name of carryNames) {
      gh([
        'release',
        'download',
        latest.tag_name,
        '--repo',
        REPO,
        '--pattern',
        name,
        '--dir',
        carryDir,
        '--clobber',
      ]);
    }
    const carriedCatalog = path.join(carryDir, 'openchamber-update.json');
    run('node', [TOOL, 'verify', carriedCatalog, PUBLIC_KEY]);
    for (let index = 0; index < lockAssets.length; index++) {
      if (!fs.existsSync(path.join(carryDir, lockAssets[index]))) {
        fail(`Failed to carry over ${lockAssets[index]} from ${latest.tag_name}.`);
      }
    }

    if (DRY_RUN) {
      const dryRunDir = String(process.env.DRY_RUN_DIR || '').trim();
      if (dryRunDir) {
        const outputDir = path.resolve(dryRunDir);
        fs.mkdirSync(outputDir, { recursive: true });
        fs.copyFileSync(apkCopy, path.join(outputDir, artifactName));
        fs.copyFileSync(hostManifestPath, path.join(outputDir, 'host-update.json'));
        fs.copyFileSync(carriedCatalog, path.join(outputDir, 'openchamber-update.json'));
        for (const lockName of lockAssets) {
          fs.copyFileSync(path.join(carryDir, lockName), path.join(outputDir, lockName));
        }
        log(`Dry run artifacts written to ${outputDir}`);
      }
      log(
        `Dry run: would publish release ${tag} (build ${versionCode}) with ${artifactName}, ` +
          `host-update.json, openchamber-update.json, and ${lockAssets.length} lockfile` +
          `${lockAssets.length === 1 ? '' : 's'}.`,
      );
      return;
    }

    const files = [apkCopy, hostManifestPath, carriedCatalog, ...lockAssets.map((name) => path.join(carryDir, name))];
    gh([
      'release',
      'create',
      tag,
      '--repo',
      REPO,
      '--target',
      target,
      '--title',
      `Pocket Chamber ${versionName}`,
      '--notes-file',
      notesPath,
      '--draft',
    ]);
    draftCreated = true;
    gh(['release', 'upload', tag, ...files, '--repo', REPO]);

    const draft = JSON.parse(gh(['release', 'view', tag, '--repo', REPO, '--json', 'isDraft,assets']));
    if (!draft.isDraft) fail(`Expected ${tag} to remain a draft before verification.`);
    const uploadedNames = new Set((draft.assets || []).map((asset) => asset.name));
    for (const required of [artifactName, 'host-update.json', 'openchamber-update.json']) {
      if (!uploadedNames.has(required)) fail(`Draft release ${tag} is missing ${required}.`);
    }

    gh(['release', 'edit', tag, '--repo', REPO, '--draft=false', '--latest']);
    draftCreated = false;
    published = true;
    log(`Published ${tag} as the latest release.`);

    const latestAfter = ghJson(`repos/${REPO}/releases/latest`);
    if (latestAfter.tag_name !== tag) {
      fail(`Latest release is ${latestAfter.tag_name} instead of ${tag} after publishing.`);
    }
    await verifyLiveManifest('host-update.json', 'host-verify', workDir);
    await verifyLiveManifest('openchamber-update.json', 'verify', workDir);
    log(`Verified live release ${tag} manifests against app/src/main/assets/update_public_key.pem.`);
  } catch (error) {
    if (draftCreated && !published) {
      try {
        gh(['release', 'delete', tag, '--repo', REPO, '--yes', '--cleanup-tag']);
        log(`Deleted unpublished draft release ${tag}.`);
      } catch (cleanupError) {
        log(`warning: failed to delete draft release ${tag}: ${cleanupError.message}`);
      }
    }
    throw error;
  } finally {
    if (keyPath) {
      try {
        fs.rmSync(keyPath, { force: true });
      } catch {
        // Best-effort cleanup of the temporary signing key.
      }
    }
    fs.rmSync(workDir, { recursive: true, force: true });
  }
}

main().catch((error) => {
  console.error(`error: ${error?.userFacing ? error.message : error?.message || 'Host release failed.'}`);
  process.exit(1);
});
