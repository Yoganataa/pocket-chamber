'use strict';

// Host preload for OpenChamber's local dictation engines. The Android
// arm64 runtime cannot load native Node addons, so this maps the two
// requested addon packages onto the verified WebAssembly builds that the
// host installs under SPEECH_ENGINE_DIR.

const Module = require('module');
const fs = require('fs');
const path = require('path');

const engineDir = process.env.SPEECH_ENGINE_DIR || '';
if (!engineDir) return;

const packages = {
  'piper-phonemize-node': {
    dir: path.join(engineDir, 'piper-phonemize'),
  },
  'sherpa-onnx-node': {
    dir: path.join(engineDir, 'sherpa-onnx'),
  },
};

let piper = null;
let sherpa = null;

function findPackage(request) {
  if (typeof request !== 'string') return null;
  const direct = packages[request];
  if (direct) return { name: request, dir: direct.dir, subpath: '' };
  for (const name of Object.keys(packages)) {
    const prefix = name + '/';
    if (!request.startsWith(prefix)) continue;
    const subpath = request.slice(prefix.length);
    if (!subpath) return null;
    const parts = subpath.split(/[\\/]+/);
    if (parts.some((part) => part === '..')) return null;
    return { name: name, dir: packages[name].dir, subpath: subpath };
  }
  return null;
}

function packageFile(match) {
  return path.join(match.dir, match.subpath || 'index.js');
}

function loadPiper() {
  if (piper) return piper;
  const entry = path.join(packages['piper-phonemize-node'].dir, 'index.js');
  if (!fs.existsSync(entry)) {
    throw new Error('Local speech engine is missing piper-phonemize. Install it in Settings.');
  }
  const wasm = require(entry);
  piper = {
    initialize: function (dataDir) {
      return wasm.initialize(dataDir || packages['piper-phonemize-node'].dir);
    },
    phonemize: function (text, voice) {
      return wasm.phonemize(text, voice);
    },
    phonemizeToString: function (text, voice) {
      return wasm.phonemizeToString(text, voice);
    },
    version: wasm.version,
  };
  return piper;
}

function loadSherpa() {
  if (sherpa) return sherpa;
  const entry = path.join(packages['sherpa-onnx-node'].dir, 'index.js');
  if (!fs.existsSync(entry)) {
    throw new Error('Local speech engine is missing sherpa-onnx. Install it in Settings.');
  }
  const wasm = require(entry);

  class OfflineRecognizer {
    constructor(config) {
      this.config = config;
      this._impl = wasm.createOfflineRecognizer(config);
    }

    createStream() {
      return this._impl.createStream();
    }

    decode(stream) {
      return this._impl.decode(stream);
    }

    getResult(stream) {
      return this._impl.getResult(stream);
    }

    free() {
      if (!this._impl) return;
      this._impl.free();
      this._impl = null;
    }
  }

  class OfflineTts {
    constructor(config) {
      this._impl = wasm.createOfflineTts(config);
      this.sampleRate = this._impl.sampleRate;
      this.lang = this._impl.lang;
      this.numSpeakers = this._impl.numSpeakers;
    }

    generate(request) {
      if (!this._impl) throw new Error('OfflineTts has been freed');
      const options = request && typeof request === 'object' ? request : {};
      const generation = options.generationConfig && typeof options.generationConfig === 'object'
        ? options.generationConfig
        : {};
      let result;
      if (Array.isArray(generation.phonemeCodepoints) || Array.isArray(generation.tokens)) {
        result = this._impl.generateWithConfig(
          typeof options.text === 'string' ? options.text : '',
          generation,
        );
      } else if (typeof options.text === 'string' && options.text.length > 0) {
        result = this._impl.generate({
          text: options.text,
          sid: generation.sid,
          speed: generation.speed,
        });
      } else {
        result = null;
      }
      if (!result) {
        return { samples: new Float32Array(0), sampleRate: 0 };
      }
      return { samples: result.samples, sampleRate: result.sampleRate };
    }

    free() {
      if (!this._impl) return;
      this._impl.free();
      this._impl = null;
    }
  }

  sherpa = {
    OfflineRecognizer: OfflineRecognizer,
    OfflineTts: OfflineTts,
    version: wasm.version,
  };
  return sherpa;
}

const originalLoad = Module._load;
const originalResolveFilename = Module._resolveFilename;

Module._resolveFilename = function (request, parent, isMain, options) {
  const match = findPackage(request);
  if (match) {
    return originalResolveFilename.call(this, packageFile(match), parent, isMain, options);
  }
  return originalResolveFilename.apply(this, arguments);
};

Module._load = function (request, parent, isMain) {
  const match = findPackage(request);
  if (match) {
    if (match.subpath) {
      return originalLoad.call(this, packageFile(match), parent, isMain);
    }
    if (match.name === 'piper-phonemize-node') return loadPiper();
    if (match.name === 'sherpa-onnx-node') return loadSherpa();
  }
  return originalLoad.apply(this, arguments);
};
