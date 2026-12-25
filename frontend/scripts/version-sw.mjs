import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const scriptDir = path.dirname(fileURLToPath(import.meta.url));
const distDir = path.resolve(scriptDir, '..', 'dist');
const swPath = path.join(distDir, 'sw.js');

if (!fs.existsSync(swPath)) {
  throw new Error(`Expected service worker at ${swPath}`);
}

const hash = crypto.createHash('sha256');

function collect(dir) {
  const entries = fs.readdirSync(dir, { withFileTypes: true }).sort((a, b) =>
    a.name.localeCompare(b.name),
  );
  for (const entry of entries) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      collect(full);
    } else if (full !== swPath) {
      hash.update(path.relative(distDir, full).replace(/\\/g, '/'));
      hash.update(fs.readFileSync(full));
    }
  }
}

collect(distDir);
const version = hash.digest('hex').slice(0, 12);
const source = fs.readFileSync(swPath, 'utf8');
if (!source.includes('__SW_VERSION__')) {
  throw new Error('__SW_VERSION__ placeholder missing from dist/sw.js');
}
fs.writeFileSync(swPath, source.replaceAll('__SW_VERSION__', version), 'utf8');
console.log(`Stamped dist/sw.js with version ${version}`);
