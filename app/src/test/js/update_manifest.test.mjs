import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../../..');
const toolPath = path.join(repoRoot, 'tools/update-manifest.mjs');

function runTool(args) {
  return spawnSync(process.execPath, [toolPath, ...args], {
    cwd: repoRoot,
    encoding: 'utf8',
  });
}

function createFixture() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pocket-update-catalog-'));
  const keys = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const privateKeyPath = path.join(dir, 'private-key.pem');
  const publicKeyPath = path.join(dir, 'public-key.pem');
  fs.writeFileSync(privateKeyPath, keys.privateKey.export({ type: 'pkcs8', format: 'pem' }));
  fs.writeFileSync(publicKeyPath, keys.publicKey.export({ type: 'spki', format: 'pem' }));
  return { dir, privateKeyPath, publicKeyPath };
}

function writeVersionFiles(fixture, version) {
  const nodePty = 'https://github.com/Yoganataa/node-pty/releases/download/v1.2.0-beta.19-android.1/node-pty-1.2.0-beta.19-android.1.tgz';
  const packageJsonPath = path.join(fixture.dir, `package-${version}.json`);
  fs.writeFileSync(packageJsonPath, `${JSON.stringify({
    name: 'openchamber-runtime',
    private: true,
    dependencies: {
      '@openchamber/web': version,
      'node-pty': nodePty,
    },
  }, null, 2)}\n`);
  const lockfile = {
    name: 'openchamber-runtime',
    lockfileVersion: 3,
    requires: true,
    packages: {
      '': {
        name: 'openchamber-runtime',
        dependencies: {
          '@openchamber/web': version,
          'node-pty': nodePty,
        },
      },
      'node_modules/@openchamber/web': {
        version,
      },
    },
  };
  const lockfilePath = path.join(fixture.dir, `lock-${version}.json`);
  fs.writeFileSync(lockfilePath, `${JSON.stringify(lockfile, null, 2)}\n`);
  return { packageJsonPath, lockfilePath };
}

function buildEntry(fixture, version, options = {}) {
  const files = writeVersionFiles(fixture, version);
  const args = [
    'entry',
    version,
    files.lockfilePath,
    `https://example.com/package-lock-${version}.json`,
    '--min-node',
    options.minNode ?? '24.14.0',
    '--release-url',
    options.releaseUrl ?? `https://github.com/Yoganataa/pocket-chamber/releases/tag/v${version}`,
    '--package-json',
    files.packageJsonPath,
  ];
  if (options.changelogFile) {
    args.push('--changelog-file', options.changelogFile);
  } else {
    args.push('--changelog', options.changelog ?? `Changes for ${version}`);
  }
  const built = runTool(args);
  return { ...built, files };
}

test('builds, signs, and verifies the signed OpenChamber version catalog', (t) => {
  const fixture = createFixture();
  t.after(() => fs.rmSync(fixture.dir, { recursive: true, force: true }));
  const changelogPath = path.join(fixture.dir, 'changelog.md');
  fs.writeFileSync(changelogPath, '## Changes\n- Faster startup\n');

  const entryResult = buildEntry(fixture, '2.12.0', { changelogFile: changelogPath });
  assert.equal(entryResult.status, 0, entryResult.stderr);
  const entry = JSON.parse(entryResult.stdout);
  assert.equal(entry.version, '2.12.0');
  assert.equal(entry.kind, undefined);
  assert.equal(entry.minOpenCodeVersion, undefined);
  assert.equal(entry.minNodeVersion, '24.14.0');
  assert.equal(entry.changelog, '## Changes\n- Faster startup');
  assert.equal(entry.releaseUrl, 'https://github.com/Yoganataa/pocket-chamber/releases/tag/v2.12.0');
  assert.equal(JSON.parse(entry.packageJson).dependencies['@openchamber/web'], '2.12.0');
  assert.equal(
    entry.artifact.sha256,
    crypto.createHash('sha256').update(fs.readFileSync(entryResult.files.lockfilePath)).digest('hex'),
  );
  assert.equal(entry.artifact.sizeBytes, fs.statSync(entryResult.files.lockfilePath).size);

  const olderResult = buildEntry(fixture, '2.11.2');
  assert.equal(olderResult.status, 0, olderResult.stderr);
  const older = JSON.parse(olderResult.stdout);
  const newerResult = buildEntry(fixture, '2.13.0', { minNode: '24.24.0' });
  assert.equal(newerResult.status, 0, newerResult.stderr);
  const newer = JSON.parse(newerResult.stdout);
  const entryPaths = [entry, older, newer].map((value, index) => {
    const file = path.join(fixture.dir, `entry-${index}.json`);
    fs.writeFileSync(file, JSON.stringify(value));
    return file;
  });

  const catalog = runTool(['catalog', ...entryPaths]);
  assert.equal(catalog.status, 0, catalog.stderr);
  const payload = JSON.parse(catalog.stdout);
  assert.equal(payload.schema, 1);
  assert.deepEqual(payload.versions.map((value) => value.version), ['2.13.0', '2.12.0', '2.11.2']);
  assert.equal(payload.version, undefined);
  assert.equal(payload.kind, undefined);

  const payloadPath = path.join(fixture.dir, 'payload.json');
  fs.writeFileSync(payloadPath, catalog.stdout);
  const envelopePath = path.join(fixture.dir, 'openchamber-update.json');
  const signed = runTool(['sign', payloadPath, fixture.privateKeyPath, envelopePath]);
  assert.equal(signed.status, 0, signed.stderr);
  const verify = runTool(['verify', envelopePath, fixture.publicKeyPath]);
  assert.equal(verify.status, 0, verify.stderr);
  assert.match(verify.stdout, /verified @openchamber\/web version catalog: 2\.13\.0, 2\.12\.0, 2\.11\.2 \(3 versions\)/);

  const envelope = JSON.parse(fs.readFileSync(envelopePath, 'utf8'));
  const tamperedPayload = Buffer.from(
    Buffer.from(envelope.payload, 'base64').toString('utf8').replace('2.12.0', '2.13.1'),
  );
  const tamperedPath = path.join(fixture.dir, 'tampered.json');
  fs.writeFileSync(tamperedPath, JSON.stringify({
    ...envelope,
    payload: tamperedPayload.toString('base64'),
  }));
  const rejected = runTool(['verify', tamperedPath, fixture.publicKeyPath]);
  assert.notEqual(rejected.status, 0);
  assert.match(rejected.stderr, /signature verification failed/);
});

test('rejects invalid entries and catalogs', (t) => {
  const fixture = createFixture();
  t.after(() => fs.rmSync(fixture.dir, { recursive: true, force: true }));
  const files = writeVersionFiles(fixture, '2.12.0');

  const missingMin = runTool([
    'entry', '2.12.0', files.lockfilePath, 'https://example.com/package-lock.json',
    '--changelog', 'Changes',
    '--release-url', 'https://example.com/release',
    '--package-json', files.packageJsonPath,
  ]);
  assert.notEqual(missingMin.status, 0);
  assert.match(missingMin.stderr, /--min-node/);

  const badRelease = buildEntry(fixture, '2.12.0', { releaseUrl: 'http://example.com/release' });
  assert.notEqual(badRelease.status, 0);
  assert.match(badRelease.stderr, /must use HTTPS/);

  const oversizedChangelog = buildEntry(fixture, '2.12.0', { changelog: 'x'.repeat(8001) });
  assert.notEqual(oversizedChangelog.status, 0);
  assert.match(oversizedChangelog.stderr, /changelog must be at most/);

  const prerelease = buildEntry(fixture, '2.12.0-beta.1');
  assert.notEqual(prerelease.status, 0);
  assert.match(prerelease.stderr, /stable version/);

  const mismatchedLockPath = path.join(fixture.dir, 'mismatch-lock.json');
  const lock = JSON.parse(fs.readFileSync(files.lockfilePath, 'utf8'));
  lock.packages[''].dependencies['node-pty'] = 'https://example.com/other.tgz';
  fs.writeFileSync(mismatchedLockPath, JSON.stringify(lock));
  const mismatched = runTool([
    'entry', '2.12.0', mismatchedLockPath, 'https://example.com/package-lock.json',
    '--min-node', '24.14.0',
    '--changelog', 'Changes',
    '--release-url', 'https://example.com/release',
    '--package-json', files.packageJsonPath,
  ]);
  assert.notEqual(mismatched.status, 0);
  assert.match(mismatched.stderr, /root dependencies must match/);

  const badVersionLock = path.join(fixture.dir, 'wrong-version-lock.json');
  const lockWrong = JSON.parse(fs.readFileSync(files.lockfilePath, 'utf8'));
  lockWrong.packages['node_modules/@openchamber/web'].version = '2.11.2';
  fs.writeFileSync(badVersionLock, JSON.stringify(lockWrong));
  const wrongVersion = runTool([
    'entry', '2.12.0', badVersionLock, 'https://example.com/package-lock.json',
    '--min-node', '24.14.0',
    '--changelog', 'Changes',
    '--release-url', 'https://example.com/release',
    '--package-json', files.packageJsonPath,
  ]);
  assert.notEqual(wrongVersion.status, 0);
  assert.match(wrongVersion.stderr, /lockfile must pin/);

  const accepted = buildEntry(fixture, '2.12.0');
  assert.equal(accepted.status, 0, accepted.stderr);
  const entryPath = path.join(fixture.dir, 'accepted.json');
  fs.writeFileSync(entryPath, accepted.stdout);
  const duplicate = runTool(['catalog', entryPath, entryPath]);
  assert.notEqual(duplicate.status, 0);
  assert.match(duplicate.stderr, /duplicate version/);

  const manyPaths = [];
  for (let major = 0; major < 21; major++) {
    const version = `1.0.${major}`;
    const payload = JSON.parse(accepted.stdout);
    payload.version = version;
    payload.packageJson = payload.packageJson.replaceAll('2.12.0', version);
    const file = path.join(fixture.dir, `many-${major}.json`);
    fs.writeFileSync(file, JSON.stringify(payload));
    manyPaths.push(file);
  }
  const tooMany = runTool(['catalog', ...manyPaths]);
  assert.notEqual(tooMany.status, 0);
  assert.match(tooMany.stderr, /too many versions/);
});
