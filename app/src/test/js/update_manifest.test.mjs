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

test('builds, signs, and verifies the signed host update manifest', (t) => {
  const fixture = createFixture();
  t.after(() => fs.rmSync(fixture.dir, { recursive: true, force: true }));
  const apkPath = path.join(fixture.dir, 'app-debug.apk');
  const apkBytes = Buffer.from('test apk payload for host update\n', 'utf8');
  fs.writeFileSync(apkPath, apkBytes);
  const changelogPath = path.join(fixture.dir, 'changelog.md');
  fs.writeFileSync(changelogPath, '## App changes\n- Signed host updates\n');

  const built = runTool([
    'host',
    '4',
    '0.3.1',
    apkPath,
    'https://github.com/Yoganataa/pocket-chamber/releases/download/v0.3.1/app-debug.apk',
    '--changelog-file',
    changelogPath,
    '--release-url',
    'https://github.com/Yoganataa/pocket-chamber/releases/tag/v0.3.1',
  ]);
  assert.equal(built.status, 0, built.stderr);
  const payload = JSON.parse(built.stdout);
  assert.equal(payload.schema, 1);
  assert.equal(payload.versionCode, 4);
  assert.equal(payload.versionName, '0.3.1');
  assert.equal(payload.artifact.url, 'https://github.com/Yoganataa/pocket-chamber/releases/download/v0.3.1/app-debug.apk');
  assert.equal(payload.artifact.sha256, crypto.createHash('sha256').update(apkBytes).digest('hex'));
  assert.equal(payload.artifact.sizeBytes, apkBytes.length);
  assert.equal(payload.changelog, '## App changes\n- Signed host updates');
  assert.equal(payload.releaseUrl, 'https://github.com/Yoganataa/pocket-chamber/releases/tag/v0.3.1');

  const payloadPath = path.join(fixture.dir, 'host-payload.json');
  fs.writeFileSync(payloadPath, built.stdout);
  const envelopePath = path.join(fixture.dir, 'host-update.json');
  const signed = runTool(['host-sign', payloadPath, fixture.privateKeyPath, envelopePath]);
  assert.equal(signed.status, 0, signed.stderr);
  const envelope = JSON.parse(fs.readFileSync(envelopePath, 'utf8'));
  assert.equal(envelope.format, 'pocket-chamber-host-update');
  const verified = runTool(['host-verify', envelopePath, fixture.publicKeyPath]);
  assert.equal(verified.status, 0, verified.stderr);
  assert.match(verified.stdout, /verified host update manifest: 0\.3\.1 \(build 4\)/);

  const catalogVerify = runTool(['verify', envelopePath, fixture.publicKeyPath]);
  assert.notEqual(catalogVerify.status, 0);
  assert.match(catalogVerify.stderr, /unexpected envelope format/);

  const tamperedPayload = Buffer.from(
    Buffer.from(envelope.payload, 'base64').toString('utf8').replace('"versionCode": 4', '"versionCode": 5'),
    'utf8',
  );
  const tamperedPath = path.join(fixture.dir, 'host-tampered.json');
  fs.writeFileSync(tamperedPath, JSON.stringify({
    ...envelope,
    payload: tamperedPayload.toString('base64'),
  }));
  const rejected = runTool(['host-verify', tamperedPath, fixture.publicKeyPath]);
  assert.notEqual(rejected.status, 0);
  assert.match(rejected.stderr, /signature verification failed/);
});

test('rejects invalid host update manifests and entries', (t) => {
  const fixture = createFixture();
  t.after(() => fs.rmSync(fixture.dir, { recursive: true, force: true }));
  const apkPath = path.join(fixture.dir, 'app-debug.apk');
  const apkBytes = Buffer.from('host apk', 'utf8');
  fs.writeFileSync(apkPath, apkBytes);
  const artifactUrl = 'https://example.com/app-debug.apk';
  const releaseUrl = 'https://example.com/release';

  const hostArgs = (versionCode, versionName = '0.3.1', extra = []) => [
    'host', versionCode, versionName, apkPath, artifactUrl,
    '--changelog', 'Changes',
    '--release-url', releaseUrl,
    ...extra,
  ];

  for (const versionCode of ['0', '01', '2147483648', 'four']) {
    const badCode = runTool(hostArgs(versionCode));
    assert.notEqual(badCode.status, 0);
    assert.match(badCode.stderr, /versionCode/);
  }
  for (const versionName of ['bad name', '-next', 'a'.repeat(65)]) {
    const badName = runTool(hostArgs('4', versionName));
    assert.notEqual(badName.status, 0);
    assert.match(badName.stderr, /versionName/);
  }
  const missingRelease = runTool([
    'host', '4', '0.3.1', apkPath, artifactUrl,
    '--changelog', 'Changes',
  ]);
  assert.notEqual(missingRelease.status, 0);
  assert.match(missingRelease.stderr, /--release-url/);
  const badArtifactUrl = runTool([
    'host', '4', '0.3.1', apkPath, 'http://example.com/app-debug.apk',
    '--changelog', 'Changes',
    '--release-url', releaseUrl,
  ]);
  assert.notEqual(badArtifactUrl.status, 0);
  assert.match(badArtifactUrl.stderr, /must use HTTPS/);
  const missingChangelog = runTool([
    'host', '4', '0.3.1', apkPath, artifactUrl,
    '--release-url', releaseUrl,
  ]);
  assert.notEqual(missingChangelog.status, 0);
  assert.match(missingChangelog.stderr, /--changelog/);
  const oversizedChangelog = runTool([
    'host', '4', '0.3.1', apkPath, artifactUrl,
    '--changelog', 'x'.repeat(8001),
    '--release-url', releaseUrl,
  ]);
  assert.notEqual(oversizedChangelog.status, 0);
  assert.match(oversizedChangelog.stderr, /changelog must be at most/);

  const validPayload = {
    schema: 1,
    versionCode: 4,
    versionName: '0.3.1',
    artifact: {
      url: artifactUrl,
      sha256: crypto.createHash('sha256').update(apkBytes).digest('hex'),
      sizeBytes: apkBytes.length,
    },
    changelog: 'Changes',
    releaseUrl,
  };
  for (const invalid of [
    { ...validPayload, schema: 2 },
    { ...validPayload, versionCode: 0 },
    { ...validPayload, versionName: 'bad name' },
    { ...validPayload, artifact: { ...validPayload.artifact, url: 'http://example.com/app.apk' } },
    { ...validPayload, artifact: { ...validPayload.artifact, sha256: 'short' } },
    { ...validPayload, artifact: { ...validPayload.artifact, sizeBytes: 0 } },
    { ...validPayload, changelog: '' },
    { ...validPayload, releaseUrl: 'http://example.com/release' },
  ]) {
    const file = path.join(fixture.dir, 'invalid-host-payload.json');
    const output = path.join(fixture.dir, 'invalid-host-envelope.json');
    fs.writeFileSync(file, JSON.stringify(invalid));
    const signed = runTool(['host-sign', file, fixture.privateKeyPath, output]);
    assert.notEqual(signed.status, 0);
  }
});
