#!/usr/bin/env node
// Runner e2e: dựng DB/Redis riêng (docker-compose.e2e.yml) → chạy API từ jar với công tắc thu phí BẬT →
// nạp seed e2e → chạy ba luồng gói (Studio, Agency, Scale) → in tổng kết → dọn dẹp.
//
//   node e2e/run.mjs                    # cả ba luồng, tự dựng + tự dọn
//   node e2e/run.mjs --list             # liệt kê luồng
//   node e2e/run.mjs --flow studio      # một luồng, lặp được: --flow studio --flow webhook-security
//   node e2e/run.mjs --plan agency      # mọi luồng của một gói (studio | agency | scale)
//   node e2e/run.mjs --build            # build lại jar trước (mvnw -DskipTests package)
//   node e2e/run.mjs --keep             # chạy xong để nguyên API + DB để soi (http://localhost:18080, psql cổng 55432)
//   node e2e/run.mjs --no-start         # dùng API + DB đang chạy sẵn (từ một lượt --keep); vẫn nạp seed
//
// Thoát mã 0 khi mọi bước PASS, 1 khi có bước FAIL, 2 khi hạ tầng hỏng.
import { spawn, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, openSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { FlowAborted } from './lib/report.mjs';

const E2E_DIR = dirname(fileURLToPath(import.meta.url));
const ROOT = resolve(E2E_DIR, '..');
const OUT = join(E2E_DIR, '.out');
const COMPOSE = join(E2E_DIR, 'docker-compose.e2e.yml');
const PORT = Number(process.env.E2E_API_PORT ?? 18080);
const BASE_URL = `http://localhost:${PORT}`;
const API_LOG = join(OUT, 'api.log');
const PID_FILE = join(OUT, 'api.pid');

// Ba luồng chính (đăng ký thật → mua → thao tác chức năng theo gói) rồi các luồng vòng đời thuê bao, nhóm theo gói.
// Tên luồng bắt đầu bằng gói của nó ⇒ `--plan agency` chạy mọi luồng của Agency.
const FLOWS = {
  studio: () => import('./flows/studio.mjs'),
  agency: () => import('./flows/agency.mjs'),
  scale: () => import('./flows/scale.mjs'),
  'studio-trial-lifecycle': () => import('./flows/studio-trial-lifecycle.mjs'),
  'studio-upgrade-agency': () => import('./flows/studio-upgrade-agency.mjs'),
  'studio-extra-seats': () => import('./flows/studio-extra-seats.mjs'),
  'agency-downgrade-studio': () => import('./flows/agency-downgrade-studio.mjs'),
  'agency-renewal-dunning': () => import('./flows/agency-renewal-dunning.mjs'),
  'agency-pool-sharing': () => import('./flows/agency-pool-sharing.mjs'),
  'scale-cancel-resubscribe': () => import('./flows/scale-cancel-resubscribe.mjs'),
  'agency-cancel-resume': () => import('./flows/agency-cancel-resume.mjs'),
  'enterprise-codes-override': () => import('./flows/enterprise-codes-override.mjs'),
  'webhook-security': () => import('./flows/webhook-security.mjs'),
  'catalog-and-roles': () => import('./flows/catalog-and-roles.mjs'),
};

const args = process.argv.slice(2);
const has = (f) => args.includes(f);
const valuesOf = (flag) => args.flatMap((a, i) => (a === flag ? [args[i + 1]] : []));
const selected = valuesOf('--flow');
const plans = valuesOf('--plan');
let flowNames = selected.length ? selected : Object.keys(FLOWS);
if (plans.length) flowNames = flowNames.filter((f) => plans.some((p) => f === p || f.startsWith(`${p}-`)));
if (has('--list')) {
  console.log(Object.keys(FLOWS).join('\n'));
  process.exit(0);
}
for (const f of flowNames) {
  if (!FLOWS[f]) {
    console.error(`--flow không hợp lệ: ${f} (xem: node e2e/run.mjs --list)`);
    process.exit(2);
  }
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function sh(cmd, cmdArgs, opts = {}) {
  const r = spawnSync(cmd, cmdArgs, { cwd: ROOT, stdio: 'inherit', shell: process.platform === 'win32', ...opts });
  if (r.status !== 0) throw new Error(`${cmd} ${cmdArgs.join(' ')} thoát mã ${r.status}`);
  return r;
}

function findJar() {
  const dir = join(ROOT, 'target');
  const jar = existsSync(dir) && readdirSync(dir).find((f) => /^hustlytasker-api-.*\.jar$/.test(f) && !f.includes('plain'));
  return jar ? join(dir, jar) : null;
}

async function waitHealthy(timeoutMs = 180000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const r = await fetch(`${BASE_URL}/actuator/health`);
      if (r.ok && (await r.text()).includes('UP')) return;
    } catch {
      // chưa mở cổng
    }
    await sleep(1000);
  }
  throw new Error(`API không lên sau ${timeoutMs / 1000}s — xem ${API_LOG}`);
}

// `java` trên PATH của Windows thường là stub javapath: nó đẻ ra JVM thật rồi thoát, nên PID của stub không dừng được
// API. Lấy java.home rồi chạy thẳng bin/java của JDK đó.
function resolveJava() {
  const r = spawnSync('java', ['-XshowSettings:properties', '-version'], { encoding: 'utf8' });
  const home = /java\.home = (.+)/.exec(`${r.stderr}${r.stdout}`)?.[1]?.trim();
  const exe = home && join(home, 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
  return exe && existsSync(exe) ? exe : 'java';
}

function startApi(jar) {
  const env = {
    ...process.env,
    SPRING_PROFILES_ACTIVE: 'local',
    SERVER_PORT: String(PORT),
    SPRING_DATASOURCE_URL: 'jdbc:postgresql://localhost:55432/hustlytasker_e2e',
    POSTGRES_USER: 'postgres',
    POSTGRES_PASSWORD: 'postgres',
    SPRING_DATA_REDIS_HOST: 'localhost',
    SPRING_DATA_REDIS_PORT: '56379',
    // Cổng thanh toán GIẢ (không tiền thật) + CÔNG TẮC TỔNG đã qua ⇒ mọi gate theo gói chặn thật như ngày thu phí.
    BILLING_MOCK: 'true',
    BILLING_ENFORCEMENT_START: '2000-01-01T00:00:00',
    EMAIL_MOCK: 'true',
    REVIEW_MOCK: 'true',
    INTEGRATION_MOCK: 'true',
    APP_BASE_URL: 'http://localhost:3000',
  };
  const log = openSync(API_LOG, 'w');
  // Prod chạy TZ=UTC (docker-compose.yml) và Clock.systemDefaultZone(); webhook Paddle cũng quy về UTC. Chạy JVM theo
  // giờ máy (+07) thì mốc kỳ thuê bao lệch 7 tiếng so với "bây giờ" của app — không phải cái prod gặp.
  // detached: API sống sót sau khi node thoát (--keep), và trên POSIX có process group để stopApi kill cả cây. Phải chạy
  // thẳng java.exe thật (resolveJava) — qua stub javapath thì JVM con mất stdout và log rỗng.
  const child = spawn(resolveJava(), ['-Duser.timezone=UTC', '-jar', jar],
    { cwd: ROOT, env, stdio: ['ignore', log, log], detached: true, windowsHide: true });
  child.unref();
  writeFileSync(PID_FILE, String(child.pid));
  return child.pid;
}

function stopApi() {
  if (!existsSync(PID_FILE)) return;
  const pid = Number(readFileSync(PID_FILE, 'utf8'));
  try {
    if (process.platform === 'win32') spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], { stdio: 'ignore' });
    else process.kill(-pid, 'SIGTERM');
  } catch {
    // đã chết
  }
}

function applySeed() {
  const sql = readFileSync(join(E2E_DIR, 'seed', 'e2e-seed.sql'));
  sh('docker', ['exec', '-i', 'hustlytasker-e2e-db', 'psql', '-q', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'hustlytasker_e2e'],
    { input: sql, stdio: ['pipe', 'inherit', 'inherit'], shell: false });
}

async function main() {
  mkdirSync(OUT, { recursive: true });
  const runId = Date.now().toString(36);

  if (!has('--no-start')) {
    if (has('--build') || !findJar()) {
      console.log('» Build jar (mvnw -DskipTests package)...');
      sh(process.platform === 'win32' ? 'mvnw.cmd' : './mvnw', ['-q', '-DskipTests', 'package']);
    }
    const jar = findJar();
    if (!jar) throw new Error('không tìm thấy target/hustlytasker-api-*.jar');
    console.log('» Dựng DB + Redis e2e (cổng 55432 / 56379, dữ liệu trong tmpfs)...');
    // Luôn bắt đầu từ sạch: container còn sót từ lượt --keep giữ cả dữ liệu lẫn bộ đếm rate limit trong Redis.
    sh('docker', ['compose', '-f', COMPOSE, 'down', '-v'], { stdio: 'ignore' });
    sh('docker', ['compose', '-f', COMPOSE, 'up', '-d', '--wait']);
    // Một API cũ còn giữ cổng sẽ trả health UP thay cho API mới (cái mới chết vì trùng cổng) — chặn ngay từ đầu.
    if (await fetch(`${BASE_URL}/actuator/health`).then(() => true, () => false)) {
      throw new Error(`cổng ${PORT} đang có tiến trình khác — chạy "node e2e/down.mjs" hoặc tắt nó trước`);
    }
    console.log(`» Chạy API ${jar} ở ${BASE_URL} (log: ${API_LOG})...`);
    startApi(jar);
  }
  await waitHealthy();
  console.log('» Nạp seed e2e/seed/e2e-seed.sql...');
  applySeed();

  const ctx = { baseUrl: BASE_URL, apiLog: API_LOG, runId };
  const flows = [];
  for (const name of flowNames) {
    const mod = await FLOWS[name]();
    console.log(`\n=== Luồng ${name.toUpperCase()} ===`);
    const flow = mod.createFlow();
    try {
      await mod.run(flow, ctx);
    } catch (e) {
      if (!(e instanceof FlowAborted)) {
        flow.results.push({ title: 'lỗi ngoài dự kiến', ok: false, error: e.stack ?? e.message });
        console.log(`  FAIL lỗi ngoài dự kiến: ${e.stack ?? e.message}`);
      } else {
        console.log(`  ${e.message}`);
      }
    }
    flows.push(flow);
  }

  console.log('\n=== Tổng kết ===');
  for (const f of flows) console.log(`  ${f.passed} PASS · ${f.failed} FAIL  ${f.name}`);
  const report = flows.map((f) => ({ flow: f.name, passed: f.passed, failed: f.failed, steps: f.results }));
  writeFileSync(join(OUT, 'report.json'), JSON.stringify({ runId, baseUrl: BASE_URL, flows: report }, null, 2));
  console.log(`  chi tiết: ${join(OUT, 'report.json')}`);
  return flows.every((f) => f.failed === 0) ? 0 : 1;
}

let code = 2;
try {
  code = await main();
} catch (e) {
  console.error(`\nHẠ TẦNG HỎNG: ${e.message}`);
} finally {
  if (!has('--keep') && !has('--no-start')) {
    stopApi();
    spawnSync('docker', ['compose', '-f', COMPOSE, 'down', '-v'], { cwd: ROOT, stdio: 'ignore', shell: process.platform === 'win32' });
  } else if (has('--keep')) {
    console.log(`\n--keep: API vẫn chạy ở ${BASE_URL} (pid trong ${PID_FILE}); dọn bằng: node e2e/down.mjs`);
  }
}
process.exit(code);
