#!/usr/bin/env node
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import process from 'node:process';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const REPO = process.env.GITHUB_REPOSITORY || 'Yoganataa/pocket-chamber';
const UPSTREAM_REPO = 'openchamber/openchamber';
const NPM_VERSION = '12.2.3';
const MAX_CHANGELOG_CHARS = 8000;
const MAX_VERSIONS = 20;
const DRY_RUN = ['1', 'true', 'yes'].includes(String(process.env.DRY_RUN || '').toLowerCase());
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const TOOL = path.join(ROOT, 'tools', 'update-manifest.mjs');
const PUBLIC_KEY = path.join(ROOT, 'app', 'src', 'main', 'assets', 'update_public_key.pem');
const PACKAGE_TEMPLATE = path.join(ROOT, 'app', 'src', 'main', 'assets', 'openchamber', 'package.json');
const STABLE_VERSION = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/;

function log(message) {
  console.log(message);
}

function fail(message) {
  console.error(`error: ${message}`);
  process.exit(1);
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

function ghJson(endpoint) {
  return JSON.parse(run('gh', ['api', endpoint]));
}

function parseStableVersion(raw, label) {
  const value = String(raw ?? '').trim();
  if (!STABLE_VERSION.test(value)) fail(`${label} must be a stable semantic version, got '${value}'`);
  return value;
}

function parseUpstreamRelease(release, expectedVersion = null) {
  if (!release || release.draft || release.prerelease) {
    fail('The upstream OpenChamber release is a draft or prerelease.');
  }
  const tag = String(release.tag_name || '').trim();
  const version = parseStableVersion(tag.replace(/^v/i, ''), `OpenChamber release tag '${tag}'`);
  if (expectedVersion && version !== expectedVersion) {
    fail(`Upstream release ${tag} does not match requested version ${expectedVersion}.`);
  }
  return { version, release };
}

function resolveUpstreamRelease() {
  const requestedRaw = String(process.env.TARGET_VERSION || '').trim();
  if (!requestedRaw) {
    const latest = ghJson(`repos/${UPSTREAM_REPO}/releases/latest`);
    return parseUpstreamRelease(latest);
  }
  const requested = parseStableVersion(requestedRaw.replace(/^v/i, ''), 'TARGET_VERSION');
  const releases = ghJson(`repos/${UPSTREAM_REPO}/releases?per_page=100`);
  const release = releases.find((item) => {
    if (item.draft || item.prerelease) return false;
    return item.tag_name === `v${requested}` || item.tag_name === requested;
  });
  if (!release) fail(`No stable upstream OpenChamber release found for ${requested}.`);
  return parseUpstreamRelease(release, requested);
}

function compareVersions(left, right) {
  const a = left.split('.').map(Number);
  const b = right.split('.').map(Number);
  for (let index = 0; index < 3; index++) {
    if (a[index] !== b[index]) return a[index] - b[index];
  }
  return 0;
}

function makeChangelog(body, version, releaseUrl) {
  let text = String(body ?? '').replace(/\u0000/g, '').trim();
  if (!text) text = `OpenChamber ${version} release.`;
  if (text.length > MAX_CHANGELOG_CHARS) {
    const suffix = `\n\nFull release notes: ${releaseUrl}`;
    const budget = Math.max(0, MAX_CHANGELOG_CHARS - suffix.length);
    let cut = text.slice(0, budget);
    const newline = cut.lastIndexOf('\n');
    if (newline > budget * 0.6) cut = cut.slice(0, newline);
    text = `${cut.trimEnd()}${suffix}`;
  }
  if (text.length > MAX_CHANGELOG_CHARS) text = text.slice(0, MAX_CHANGELOG_CHARS).trimEnd();
  if (!text.trim()) text = `OpenChamber ${version} release.`;
  return text;
}

async function resolveMinNodeVersion(version) {
  const url = `https://registry.npmjs.org/@openchamber%2Fweb/${encodeURIComponent(version)}`;
  const response = await fetch(url, {
    headers: { 'User-Agent': 'pocket-chamber-catalog-sync' },
    signal: AbortSignal.timeout(30_000),
  });
  if (!response.ok) {
    fail(`Unable to read @openchamber/web@${version} from npm (HTTP ${response.status}).`);
  }
  const metadata = await response.json();
  const engine = String(metadata?.engines?.node ?? '');
  const match = /(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)/.exec(engine);
  if (!match) {
    fail(`@openchamber/web@${version} does not declare a concrete Node.js engine version ('${engine}').`);
  }
  return parseStableVersion(match[0], `@openchamber/web@${version} engines.node`);
}

function generateLockfile(version, workDir) {
  const lockDir = path.join(workDir, 'lock');
  fs.mkdirSync(lockDir, { recursive: true });
  const pkg = JSON.parse(fs.readFileSync(PACKAGE_TEMPLATE, 'utf8'));
  pkg.dependencies = {
    ...pkg.dependencies,
    '@openchamber/web': version,
  };
  fs.writeFileSync(path.join(lockDir, 'package.json'), `${JSON.stringify(pkg, null, 2)}\n`);
  const preload = path.join(workDir, 'android-platform.cjs');
  fs.writeFileSync(
    preload,
    'Object.defineProperty(process, "platform", { value: "android" });\n' +
      'Object.defineProperty(process, "arch", { value: "arm64" });\n',
  );
  log(`Generating package-lock.json for @openchamber/web ${version} with npm ${NPM_VERSION}...`);
  run(
    'npx',
    [
      '--yes',
      `npm@${NPM_VERSION}`,
      'install',
      '--package-lock-only',
      '--ignore-scripts',
      '--os=android',
      '--cpu=arm64',
      '--omit=dev',
      '--no-audit',
      '--no-fund',
      '--allow-remote=all',
    ],
    {
      cwd: lockDir,
      env: {
        ...process.env,
        NODE_OPTIONS: `--require=${preload}`,
        NPM_CONFIG_UPDATE_NOTIFIER: 'false',
      },
    },
  );
  const lockPath = path.join(lockDir, 'package-lock.json');
  if (!fs.existsSync(lockPath)) fail('npm did not produce package-lock.json.');
  const outputPath = path.join(workDir, `package-lock-${version}.json`);
  fs.copyFileSync(lockPath, outputPath);
  return outputPath;
}

async function main() {
  const signingKey = String(process.env.OPENCHAMBER_UPDATE_SIGNING_KEY || '');
  if (!signingKey.trim()) {
    fail('OPENCHAMBER_UPDATE_SIGNING_KEY is not configured.');
  }

  const workDir = fs.mkdtempSync(path.join(os.tmpdir(), 'openchamber-catalog-'));
  let keyPath = null;
  try {
    const { version, release: upstreamRelease } = resolveUpstreamRelease();
    const hostRelease = ghJson(`repos/${REPO}/releases/latest`);
    if (!hostRelease || !hostRelease.tag_name) fail(`No latest release found for ${REPO}.`);
    const releaseTag = String(hostRelease.tag_name);
    const assets = Array.isArray(hostRelease.assets) ? hostRelease.assets : [];

    let existingVersions = [];
    const catalogAsset = assets.find((asset) => asset.name === 'openchamber-update.json');
    if (catalogAsset) {
      const downloadDir = path.join(workDir, 'catalog');
      fs.mkdirSync(downloadDir, { recursive: true });
      run('gh', [
        'release',
        'download',
        releaseTag,
        '--repo',
        REPO,
        '--pattern',
        'openchamber-update.json',
        '--dir',
        downloadDir,
        '--clobber',
      ]);
      const downloadedCatalog = path.join(downloadDir, 'openchamber-update.json');
      run('node', [TOOL, 'verify', downloadedCatalog, PUBLIC_KEY]);
      const envelope = JSON.parse(fs.readFileSync(downloadedCatalog, 'utf8'));
      const payload = JSON.parse(Buffer.from(envelope.payload, 'base64').toString('utf8'));
      existingVersions = Array.isArray(payload.versions) ? payload.versions : [];
    } else {
      log('No existing openchamber-update.json in the latest release; starting a new catalog.');
    }

    if (existingVersions.some((entry) => entry.version === version)) {
      log(`OpenChamber ${version} is already in the signed catalog (${releaseTag}); nothing to do.`);
      return;
    }

    if (!assets.some((asset) => asset.name === 'host-update.json')) {
      fail(
        `Latest release ${releaseTag} is missing host-update.json; refusing to publish a catalog that would make the latest channel inconsistent.`,
      );
    }

    const minNodeVersion = await resolveMinNodeVersion(version);
    const lockfilePath = generateLockfile(version, workDir);
    const lockfileName = path.basename(lockfilePath);
    const artifactUrl = `https://github.com/${REPO}/releases/download/${releaseTag}/${lockfileName}`;
    const changelog = makeChangelog(upstreamRelease.body, version, upstreamRelease.html_url);
    const changelogPath = path.join(workDir, 'changelog.md');
    fs.writeFileSync(changelogPath, changelog);

    log(`Building catalog entry for OpenChamber ${version} (min Node.js ${minNodeVersion})...`);
    const entryText = run('node', [
      TOOL,
      'entry',
      version,
      lockfilePath,
      artifactUrl,
      '--min-node',
      minNodeVersion,
      '--changelog-file',
      changelogPath,
      '--release-url',
      upstreamRelease.html_url,
    ]);
    const newEntry = JSON.parse(entryText);
    const merged = [...existingVersions.filter((entry) => entry.version !== version), newEntry]
      .sort((left, right) => compareVersions(right.version, left.version))
      .slice(0, MAX_VERSIONS);
    const entriesPath = path.join(workDir, 'entries.json');
    fs.writeFileSync(entriesPath, `${JSON.stringify(merged, null, 2)}\n`);
    const payloadText = run('node', [TOOL, 'catalog', entriesPath]);
    const payloadPath = path.join(workDir, 'payload.json');
    fs.writeFileSync(payloadPath, payloadText);

    keyPath = path.join(workDir, 'update-signing-key.pem');
    fs.writeFileSync(
      keyPath,
      signingKey.endsWith('\n') ? signingKey : `${signingKey}\n`,
      { mode: 0o600 },
    );
    const catalogPath = path.join(workDir, 'openchamber-update.json');
    run('node', [TOOL, 'sign', payloadPath, keyPath, catalogPath]);
    run('node', [TOOL, 'verify', catalogPath, PUBLIC_KEY]);
    log(
      `Signed catalog now lists ${merged.map((entry) => entry.version).join(', ')} ` +
        `(${merged.length} version${merged.length === 1 ? '' : 's'}).`,
    );

    if (DRY_RUN) {
      const dryRunDir = String(process.env.DRY_RUN_DIR || '').trim();
      if (dryRunDir) {
        const outputDir = path.resolve(dryRunDir);
        fs.mkdirSync(outputDir, { recursive: true });
        fs.copyFileSync(lockfilePath, path.join(outputDir, lockfileName));
        fs.copyFileSync(catalogPath, path.join(outputDir, 'openchamber-update.json'));
        log(`Dry run artifacts written to ${outputDir}`);
      }
      log(
        `Dry run: would upload ${lockfileName} and openchamber-update.json to release ${releaseTag}.`,
      );
      return;
    }

    run('gh', ['release', 'upload', releaseTag, lockfilePath, '--repo', REPO, '--clobber']);
    log(`Uploaded ${lockfileName} to release ${releaseTag}.`);
    run('gh', ['release', 'upload', releaseTag, catalogPath, '--repo', REPO, '--clobber']);
    log(`Published openchamber-update.json with OpenChamber ${version} to release ${releaseTag}.`);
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
  fail(error?.message || 'Catalog sync failed.');
});
