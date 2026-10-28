#!/usr/bin/env node
// Dọn sau `node e2e/run.mjs --keep`: tắt API (pid trong e2e/.out/api.pid) và xoá DB/Redis e2e.
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync, rmSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const E2E_DIR = dirname(fileURLToPath(import.meta.url));
const pidFile = join(E2E_DIR, '.out', 'api.pid');
if (existsSync(pidFile)) {
  const pid = readFileSync(pidFile, 'utf8').trim();
  if (process.platform === 'win32') spawnSync('taskkill', ['/PID', pid, '/T', '/F'], { stdio: 'ignore' });
  else spawnSync('kill', ['--', `-${pid}`], { stdio: 'ignore' });
  rmSync(pidFile);
}
spawnSync('docker', ['compose', '-f', join(E2E_DIR, 'docker-compose.e2e.yml'), 'down', '-v'],
  { cwd: resolve(E2E_DIR, '..'), stdio: 'inherit', shell: process.platform === 'win32' });
