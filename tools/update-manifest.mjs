#!/usr/bin/env node
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import process from 'node:process';

const ENVELOPE_FORMAT = 'pocket-chamber-openchamber-update';
const HOST_ENVELOPE_FORMAT = 'pocket-chamber-host-update';
const PACKAGE_NAME = '@openchamber/web';
const MAX_ENVELOPE_BYTES = 128 * 1024;
const MAX_PAYLOAD_BYTES = 64 * 1024;
const MAX_SIGNATURE_BYTES = 512;
const MAX_ARTIFACT_BYTES = 2 * 1024 * 1024 * 1024;
const MAX_HOST_ARTIFACT_BYTES = 512 * 1024 * 1024;
const MAX_HOST_VERSION_CODE = 2147483647;
const MAX_CHANGELOG_CHARS = 8000;
const MAX_RELEASE_URL_CHARS = 2048;
const MAX_VERSIONS = 20;
const MAX_PACKAGE_JSON_CHARS = 8192;
const HOST_VERSION_NAME = /^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$/;
const SEMVER = /^[vV]?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$/;
const STRICT_SEMVER = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z.-]+))?$/;
const STABLE_SEMVER = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/;

function usage() {
  console.error(`Usage:
  node tools/update-manifest.mjs entry <version> <lockfile> <artifact-url> --min-node X.Y.Z --changelog <text> --release-url <https-url> [--package-json path]
  node tools/update-manifest.mjs entry <version> <lockfile> <artifact-url> --min-node X.Y.Z --changelog-file <path> --release-url <https-url> [--package-json path]
  node tools/update-manifest.mjs catalog <entry.json> [...]
  node tools/update-manifest.mjs sign <payload.json> <private-key.pem> <output.json>
  node tools/update-manifest.mjs verify <envelope.json> <public-key.pem>
  node tools/update-manifest.mjs host <version-code> <version-name> <apk-path> <artifact-url> --changelog <text> --release-url <https-url>
  node tools/update-manifest.mjs host <version-code> <version-name> <apk-path> <artifact-url> --changelog-file <path> --release-url <https-url>
  node tools/update-manifest.mjs host-sign <payload.json> <private-key.pem> <output.json>
  node tools/update-manifest.mjs host-verify <envelope.json> <public-key.pem>`);
}

function fail(message) {
  console.error(`error: ${message}`);
  process.exit(1);
}

function sha256File(file) {
  return crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
}

function parseSemver(value) {
  const match = SEMVER.exec(String(value).trim());
  if (!match) return null;
  const prerelease = match[4] ? match[4].split('.') : [];
  if (match[4] && prerelease.some((part) => part === '' || (part.length > 1 && /^\d+$/.test(part) && part.startsWith('0')))) {
    return null;
  }
  return {
    major: Number(match[1]),
    minor: Number(match[2]),
    patch: Number(match[3]),
    prerelease,
  };
}

function compareSemver(left, right) {
  for (const key of ['major', 'minor', 'patch']) {
    if (left[key] !== right[key]) return left[key] < right[key] ? -1 : 1;
  }
  if (left.prerelease.length === 0 && right.prerelease.length === 0) return 0;
  if (left.prerelease.length === 0) return 1;
  if (right.prerelease.length === 0) return -1;
  const shared = Math.min(left.prerelease.length, right.prerelease.length);
  for (let index = 0; index < shared; index++) {
    const a = left.prerelease[index];
    const b = right.prerelease[index];
    if (a === b) continue;
    const aNum = /^\d+$/.test(a) ? Number(a) : null;
    const bNum = /^\d+$/.test(b) ? Number(b) : null;
    if (aNum !== null && bNum !== null) return aNum < bNum ? -1 : 1;
    if (aNum !== null) return -1;
    if (bNum !== null) return 1;
    return a < b ? -1 : 1;
  }
  return left.prerelease.length === right.prerelease.length ? 0 : (left.prerelease.length < right.prerelease.length ? -1 : 1);
}

function canonicalSemver(label, value, { stable }) {
  const raw = String(value ?? '').trim();
  if (!STRICT_SEMVER.test(raw)) fail(`${label} must use canonical semantic version form, got '${raw}'`);
  const parsed = parseSemver(raw);
  if (!parsed) fail(`${label} must be a valid semantic version, got '${raw}'`);
  if (stable && parsed.prerelease.length > 0) fail(`${label} must be a stable version, got '${raw}'`);
  return raw;
}

function requireHttpsUrl(label, value, maxChars = MAX_RELEASE_URL_CHARS) {
  const raw = String(value ?? '').trim();
  if (!raw || raw.length > maxChars) fail(`${label} must be a non-empty HTTPS URL up to ${maxChars} characters`);
  let parsed;
  try {
    parsed = new URL(raw);
  } catch {
    fail(`${label} is invalid: ${raw}`);
  }
  if (parsed.protocol !== 'https:') fail(`${label} must use HTTPS`);
  if (!parsed.hostname) fail(`${label} is missing a host`);
  if (parsed.username || parsed.password) fail(`${label} must not contain credentials`);
  return raw;
}

function parseOptions(args) {
  const positional = [];
  const options = new Map();
  for (let index = 0; index < args.length; index++) {
    const arg = args[index];
    if (!arg.startsWith('--')) {
      positional.push(arg);
      continue;
    }
    const value = args[index + 1];
    if (value == null || value.startsWith('--')) fail(`missing value for ${arg}`);
    options.set(arg.slice(2), value);
    index++;
  }
  return { positional, options };
}

function validatePackageJson(label, version, packageJson) {
  if (typeof packageJson !== 'string' || packageJson.trim() === '') {
    fail(`${label} packageJson must be a non-empty string`);
  }
  if (packageJson.length > MAX_PACKAGE_JSON_CHARS) {
    fail(`${label} packageJson must be at most ${MAX_PACKAGE_JSON_CHARS} characters`);
  }
  let parsed;
  try {
    parsed = JSON.parse(packageJson);
  } catch (error) {
    fail(`${label} packageJson is not valid JSON: ${error.message}`);
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    fail(`${label} packageJson must be a JSON object`);
  }
  const spec = parsed.dependencies?.[PACKAGE_NAME];
  if (spec !== version) {
    fail(`${label} packageJson must pin ${PACKAGE_NAME} to '${version}', got '${spec}'`);
  }
  return parsed;
}

function validateEntryFields(entry, label) {
  if (!entry || typeof entry !== 'object' || Array.isArray(entry)) fail(`${label} must be a JSON object`);
  const version = canonicalSemver(`${label} version`, entry.version, { stable: true });
  const minNodeVersion = canonicalSemver(`${label} minNodeVersion`, entry.minNodeVersion, { stable: false });
  const packageJson = entry.packageJson;
  validatePackageJson(label, version, packageJson);
  const artifact = entry.artifact;
  if (!artifact || typeof artifact !== 'object' || Array.isArray(artifact)) {
    fail(`${label} is missing artifact metadata`);
  }
  const url = requireHttpsUrl(`${label} artifact.url`, artifact.url, 2048);
  if (!/^[0-9a-f]{64}$/.test(String(artifact.sha256 ?? ''))) {
    fail(`${label} artifact.sha256 must be 64 lowercase hexadecimal characters`);
  }
  if (!Number.isSafeInteger(artifact.sizeBytes) || artifact.sizeBytes <= 0 || artifact.sizeBytes > MAX_ARTIFACT_BYTES) {
    fail(`${label} artifact.sizeBytes has an invalid size: ${artifact.sizeBytes}`);
  }
  if (typeof entry.changelog !== 'string') fail(`${label} changelog must be a string`);
  const changelog = entry.changelog.trim();
  if (!changelog) fail(`${label} changelog must not be empty`);
  if (changelog.length > MAX_CHANGELOG_CHARS) {
    fail(`${label} changelog must be at most ${MAX_CHANGELOG_CHARS} characters`);
  }
  if (changelog.includes('\u0000')) fail(`${label} changelog must not contain NUL`);
  const releaseUrl = requireHttpsUrl(`${label} releaseUrl`, entry.releaseUrl);
  return {
    version,
    minNodeVersion,
    packageJson,
    artifact: {
      url,
      sha256: artifact.sha256,
      sizeBytes: artifact.sizeBytes,
    },
    changelog,
    releaseUrl,
  };
}

function validateCatalogPayload(payload) {
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) fail('payload must be a JSON object');
  if (payload.schema !== 1) fail('payload schema must be 1');
  if (!Array.isArray(payload.versions)) fail('payload is missing the versions list');
  if (payload.versions.length === 0) fail('payload has no versions');
  if (payload.versions.length > MAX_VERSIONS) fail(`payload has too many versions (${payload.versions.length})`);
  const seen = new Set();
  const validated = payload.versions.map((entry, index) => {
    const clean = validateEntryFields(entry, `versions[${index}]`);
    if (seen.has(clean.version)) fail(`payload contains duplicate version '${clean.version}'`);
    seen.add(clean.version);
    return clean;
  });
  return { schema: 1, versions: validated };
}

function validateHostPayload(payload) {
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) fail('host payload must be a JSON object');
  if (payload.schema !== 1) fail('host payload schema must be 1');
  if (!Number.isSafeInteger(payload.versionCode) || payload.versionCode < 1 || payload.versionCode > MAX_HOST_VERSION_CODE) {
    fail(`host payload versionCode must be an integer between 1 and ${MAX_HOST_VERSION_CODE}`);
  }
  const versionName = payload.versionName;
  if (typeof versionName !== 'string' || !HOST_VERSION_NAME.test(versionName)) {
    fail('host payload versionName must be 1-64 characters of letters, digits, dot, underscore, plus, or hyphen, starting with a letter or digit');
  }
  const artifact = payload.artifact;
  if (!artifact || typeof artifact !== 'object' || Array.isArray(artifact)) {
    fail('host payload is missing artifact metadata');
  }
  const url = requireHttpsUrl('host artifact URL', artifact.url, 2048);
  if (!/^[0-9a-f]{64}$/.test(String(artifact.sha256 ?? ''))) {
    fail('host artifact.sha256 must be 64 lowercase hexadecimal characters');
  }
  if (!Number.isSafeInteger(artifact.sizeBytes) || artifact.sizeBytes <= 0 || artifact.sizeBytes > MAX_HOST_ARTIFACT_BYTES) {
    fail(`host artifact.sizeBytes has an invalid size: ${artifact.sizeBytes}`);
  }
  if (typeof payload.changelog !== 'string') fail('host changelog must be a string');
  const changelog = payload.changelog.trim();
  if (!changelog) fail('host changelog must not be empty');
  if (changelog.length > MAX_CHANGELOG_CHARS) {
    fail(`host changelog must be at most ${MAX_CHANGELOG_CHARS} characters`);
  }
  if (changelog.includes('\u0000')) fail('host changelog must not contain NUL');
  const releaseUrl = requireHttpsUrl('host releaseUrl', payload.releaseUrl);
  return {
    schema: 1,
    versionCode: payload.versionCode,
    versionName,
    artifact: {
      url,
      sha256: artifact.sha256,
      sizeBytes: artifact.sizeBytes,
    },
    changelog,
    releaseUrl,
  };
}

function readChangelogOption(options, command) {
  let changelog;
  if (options.has('changelog-file')) {
    changelog = fs.readFileSync(options.get('changelog-file'), 'utf8');
  } else if (options.has('changelog')) {
    changelog = options.get('changelog');
  } else {
    fail(`${command} requires --changelog <text> or --changelog-file <path>`);
  }
  changelog = changelog.trim();
  if (!changelog) fail('changelog must not be empty');
  if (changelog.length > MAX_CHANGELOG_CHARS) {
    fail(`changelog must be at most ${MAX_CHANGELOG_CHARS} characters`);
  }
  if (changelog.includes('\u0000')) fail('changelog must not contain NUL');
  return changelog;
}

function entryCommand(args) {
  const { positional, options } = parseOptions(args);
  if (positional.length !== 3) {
    usage();
    process.exit(1);
  }
  const [version, lockfilePath, artifactUrl] = positional;
  canonicalSemver('version', version, { stable: true });
  const minNode = options.get('min-node');
  const releaseUrl = options.get('release-url');
  if (!minNode) fail('entry requires --min-node <version>');
  if (!releaseUrl) fail('entry requires --release-url <https-url>');
  canonicalSemver('min-node', minNode, { stable: false });
  const url = requireHttpsUrl('artifact URL', artifactUrl, 2048);
  const release = requireHttpsUrl('release URL', releaseUrl);

  const changelog = readChangelogOption(options, 'entry');

  const packageJsonPath = options.get('package-json') ?? path.join(
    process.cwd(),
    'app/src/main/assets/openchamber/package.json',
  );
  const packageJson = JSON.parse(fs.readFileSync(packageJsonPath, 'utf8'));
  packageJson.dependencies = {
    ...packageJson.dependencies,
    [PACKAGE_NAME]: version,
  };

  const lockBytes = fs.readFileSync(lockfilePath);
  const lockfile = JSON.parse(lockBytes.toString('utf8'));
  const rootDependencies = lockfile?.packages?.['']?.dependencies;
  const rootSpec = rootDependencies?.[PACKAGE_NAME];
  const resolvedVersion = lockfile?.packages?.[`node_modules/${PACKAGE_NAME}`]?.version;
  if (rootSpec !== version || resolvedVersion !== version) {
    fail(
      `lockfile must pin ${PACKAGE_NAME} to ${version} in packages[""].dependencies and node_modules/${PACKAGE_NAME}`,
    );
  }
  const expectedDeps = Object.entries(packageJson.dependencies ?? {})
    .map(([name, spec]) => `${name}=${spec}`)
    .sort();
  const actualDeps = Object.entries(rootDependencies ?? {})
    .map(([name, spec]) => `${name}=${spec}`)
    .sort();
  if (JSON.stringify(actualDeps) !== JSON.stringify(expectedDeps)) {
    fail('lockfile root dependencies must match packageJson dependencies');
  }
  if (lockBytes.length <= 0 || lockBytes.length > MAX_ARTIFACT_BYTES) {
    fail(`lockfile artifact size is invalid: ${lockBytes.length} bytes`);
  }

  const entry = validateEntryFields({
    version,
    minNodeVersion: minNode,
    packageJson: `${JSON.stringify(packageJson, null, 2)}\n`,
    artifact: {
      url,
      sha256: sha256File(lockfilePath),
      sizeBytes: lockBytes.length,
    },
    changelog,
    releaseUrl: release,
  }, 'entry');
  process.stdout.write(`${JSON.stringify(entry, null, 2)}\n`);
}

function hostCommand(args) {
  const { positional, options } = parseOptions(args);
  if (positional.length !== 4) {
    usage();
    process.exit(1);
  }
  const [versionCodeRaw, versionName, apkPath, artifactUrl] = positional;
  if (!/^[1-9][0-9]*$/.test(versionCodeRaw)) {
    fail(`versionCode must be a canonical positive integer, got '${versionCodeRaw}'`);
  }
  const versionCode = Number(versionCodeRaw);
  if (!Number.isSafeInteger(versionCode) || versionCode > MAX_HOST_VERSION_CODE) {
    fail(`versionCode must be between 1 and ${MAX_HOST_VERSION_CODE}`);
  }
  if (!HOST_VERSION_NAME.test(versionName)) {
    fail(`versionName must be 1-64 characters of letters, digits, dot, underscore, plus, or hyphen, starting with a letter or digit, got '${versionName}'`);
  }
  const releaseUrl = options.get('release-url');
  if (!releaseUrl) fail('host requires --release-url <https-url>');
  const release = requireHttpsUrl('host release URL', releaseUrl);
  const url = requireHttpsUrl('host artifact URL', artifactUrl, 2048);
  const changelog = readChangelogOption(options, 'host');
  const apkBytes = fs.readFileSync(apkPath);
  if (apkBytes.length <= 0 || apkBytes.length > MAX_HOST_ARTIFACT_BYTES) {
    fail(`host APK size is invalid: ${apkBytes.length} bytes`);
  }
  const payload = validateHostPayload({
    schema: 1,
    versionCode,
    versionName,
    artifact: {
      url,
      sha256: crypto.createHash('sha256').update(apkBytes).digest('hex'),
      sizeBytes: apkBytes.length,
    },
    changelog,
    releaseUrl: release,
  });
  const bytes = Buffer.from(`${JSON.stringify(payload, null, 2)}\n`, 'utf8');
  if (bytes.length > MAX_PAYLOAD_BYTES) fail(`host payload exceeds ${MAX_PAYLOAD_BYTES} bytes`);
  process.stdout.write(bytes);
}

function catalogCommand(args) {
  if (args.length === 0) {
    usage();
    process.exit(1);
  }
  const entries = [];
  for (const entryPath of args) {
    const parsed = JSON.parse(fs.readFileSync(entryPath, 'utf8'));
    if (Array.isArray(parsed)) {
      entries.push(...parsed);
    } else if (parsed && Array.isArray(parsed.versions)) {
      entries.push(...parsed.versions);
    } else {
      entries.push(parsed);
    }
  }
  if (entries.length > MAX_VERSIONS) fail(`catalog has too many versions (${entries.length})`);
  const validated = entries.map((entry, index) => validateEntryFields(entry, `entries[${index}]`));
  const sorted = validated.slice().sort((a, b) => compareSemver(parseSemver(b.version), parseSemver(a.version)));
  const payload = validateCatalogPayload({ schema: 1, versions: sorted });
  const bytes = Buffer.from(`${JSON.stringify(payload, null, 2)}\n`, 'utf8');
  if (bytes.length > MAX_PAYLOAD_BYTES) fail(`catalog payload exceeds ${MAX_PAYLOAD_BYTES} bytes`);
  process.stdout.write(bytes);
}

function validatePublicKey(key) {
  if (key.asymmetricKeyType !== 'ec') fail('public key must be an EC P-256 key');
  if (key.asymmetricKeyDetails?.namedCurve && key.asymmetricKeyDetails.namedCurve !== 'prime256v1') {
    fail('public key must use the P-256 curve');
  }
}

function validatePrivateKey(key) {
  if (key.asymmetricKeyType !== 'ec') fail('private key must be an EC P-256 key');
  if (key.asymmetricKeyDetails?.namedCurve && key.asymmetricKeyDetails.namedCurve !== 'prime256v1') {
    fail('private key must use the P-256 curve');
  }
}

function signPayload(args, format, validatePayload) {
  if (args.length !== 3) {
    usage();
    process.exit(1);
  }
  const [payloadPath, privateKeyPath, outputPath] = args;
  const payloadBytes = fs.readFileSync(payloadPath);
  if (payloadBytes.length === 0 || payloadBytes.length > MAX_PAYLOAD_BYTES) {
    fail(`payload must be at most ${MAX_PAYLOAD_BYTES} bytes`);
  }
  const payload = JSON.parse(payloadBytes.toString('utf8'));
  validatePayload(payload);
  const privateKey = crypto.createPrivateKey(fs.readFileSync(privateKeyPath, 'utf8'));
  validatePrivateKey(privateKey);
  const signature = crypto.sign('sha256', payloadBytes, {
    key: privateKey,
    dsaEncoding: 'der',
  });
  if (signature.length > MAX_SIGNATURE_BYTES) fail('signature is too large');
  const envelope = {
    format,
    payload: payloadBytes.toString('base64'),
    signature: signature.toString('base64'),
  };
  const output = `${JSON.stringify(envelope, null, 2)}\n`;
  if (Buffer.byteLength(output, 'utf8') > MAX_ENVELOPE_BYTES) {
    fail(`envelope exceeds ${MAX_ENVELOPE_BYTES} bytes`);
  }
  fs.writeFileSync(outputPath, output);
  console.error(`wrote ${outputPath}`);
}

function verifyEnvelope(args, format, validatePayload) {
  if (args.length !== 2) {
    usage();
    process.exit(1);
  }
  const [envelopePath, publicKeyPath] = args;
  const envelopeBytes = fs.readFileSync(envelopePath);
  if (envelopeBytes.length > MAX_ENVELOPE_BYTES) fail(`envelope exceeds ${MAX_ENVELOPE_BYTES} bytes`);
  const envelope = JSON.parse(envelopeBytes.toString('utf8'));
  if (envelope.format !== format) fail('unexpected envelope format');
  if (typeof envelope.payload !== 'string' || typeof envelope.signature !== 'string' || !envelope.payload || !envelope.signature) {
    fail('envelope is missing payload or signature');
  }
  const payload = Buffer.from(envelope.payload, 'base64');
  const signature = Buffer.from(envelope.signature, 'base64');
  if (payload.length === 0 || payload.length > MAX_PAYLOAD_BYTES) fail('payload has an invalid size');
  if (signature.length === 0 || signature.length > MAX_SIGNATURE_BYTES) fail('signature has an invalid size');
  const publicKey = crypto.createPublicKey(fs.readFileSync(publicKeyPath, 'utf8'));
  validatePublicKey(publicKey);
  const valid = crypto.verify('sha256', payload, {
    key: publicKey,
    dsaEncoding: 'der',
  }, signature);
  if (!valid) fail('signature verification failed');
  return validatePayload(JSON.parse(payload.toString('utf8')));
}

function signCommand(args) {
  signPayload(args, ENVELOPE_FORMAT, validateCatalogPayload);
}

function verifyCommand(args) {
  const parsed = verifyEnvelope(args, ENVELOPE_FORMAT, validateCatalogPayload);
  const sorted = parsed.versions.slice().sort((a, b) => compareSemver(parseSemver(b.version), parseSemver(a.version)));
  console.log(`verified ${PACKAGE_NAME} version catalog: ${sorted.map((entry) => entry.version).join(', ')} (${sorted.length} versions)`);
}

function hostSignCommand(args) {
  signPayload(args, HOST_ENVELOPE_FORMAT, validateHostPayload);
}

function hostVerifyCommand(args) {
  const parsed = verifyEnvelope(args, HOST_ENVELOPE_FORMAT, validateHostPayload);
  console.log(`verified host update manifest: ${parsed.versionName} (build ${parsed.versionCode})`);
}

const [command, ...rest] = process.argv.slice(2);
switch (command) {
  case 'entry':
    entryCommand(rest);
    break;
  case 'catalog':
    catalogCommand(rest);
    break;
  case 'sign':
    signCommand(rest);
    break;
  case 'verify':
    verifyCommand(rest);
    break;
  case 'host':
    hostCommand(rest);
    break;
  case 'host-sign':
    hostSignCommand(rest);
    break;
  case 'host-verify':
    hostVerifyCommand(rest);
    break;
  default:
    usage();
    process.exit(1);
}
