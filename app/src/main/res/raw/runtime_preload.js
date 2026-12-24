'use strict';

// Android SELinux denies hard links inside app-private storage, even for
// files owned by the app. OpenChamber's usage-history lock uses fs.linkSync
// as an exclusive-create step, so fall back to an atomic exclusive copy.

const fs = require('node:fs');

const originalLinkSync = fs.linkSync;
const fallbackCodes = new Set(['EACCES', 'EPERM', 'ENOTSUP', 'EOPNOTSUPP']);

fs.linkSync = function linkSync(existingPath, newPath) {
  try {
    return originalLinkSync.call(fs, existingPath, newPath);
  } catch (error) {
    if (!error || !fallbackCodes.has(error.code)) throw error;
    return fs.copyFileSync(existingPath, newPath, fs.constants.COPYFILE_EXCL);
  }
};
