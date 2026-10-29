// Ghi kết quả từng bước của một luồng. Một bước hỏng KHÔNG dừng cả luồng (trừ khi bước đó là tiền đề —
// gọi `must`), để một lượt chạy cho thấy được hết những gì gãy chứ không chỉ cái đầu tiên.
import { ApiError } from './http.mjs';

const color = (c, s) => (process.stdout.isTTY ? `\x1b[${c}m${s}\x1b[0m` : s);

export class Flow {
  constructor(name) {
    this.name = name;
    this.results = [];
  }

  async step(title, fn) {
    const started = Date.now();
    try {
      const value = await fn();
      this.results.push({ title, ok: true, ms: Date.now() - started });
      console.log(`  ${color(32, 'PASS')} ${title}`);
      return value;
    } catch (e) {
      this.results.push({ title, ok: false, ms: Date.now() - started, error: e.message });
      console.log(`  ${color(31, 'FAIL')} ${title}\n       ${e.message}`);
      return undefined;
    }
  }

  /** Như step nhưng hỏng thì dừng luồng — dùng cho bước mà mọi bước sau phụ thuộc (đăng ký, đăng nhập, kích hoạt gói). */
  async must(title, fn) {
    const before = this.results.length;
    const value = await this.step(title, fn);
    if (!this.results[before].ok) throw new FlowAborted(title);
    return value;
  }

  get passed() { return this.results.filter((r) => r.ok).length; }
  get failed() { return this.results.filter((r) => !r.ok).length; }
}

export class FlowAborted extends Error {
  constructor(title) {
    super(`dừng luồng: bước tiền đề "${title}" hỏng`);
  }
}

export function assert(cond, message) {
  if (!cond) throw new Error(message);
}

export function assertEq(actual, expected, what) {
  if (actual !== expected) throw new Error(`${what}: mong ${JSON.stringify(expected)}, nhận ${JSON.stringify(actual)}`);
}

/**
 * Chạy `fn` và đòi nó bị TỪ CHỐI với đúng mã nghiệp vụ (`code` trong ApiResponse lỗi). Được phép ⇒ hỏng:
 * đó chính là gate theo gói bị thủng.
 */
export async function expectRejected(fn, expectedCode, what) {
  try {
    await fn();
  } catch (e) {
    if (!(e instanceof ApiError)) throw e;
    if (expectedCode !== undefined && e.code !== expectedCode) {
      throw new Error(`${what}: bị chặn nhưng sai mã — mong ${expectedCode}, nhận ${e.code} (HTTP ${e.status}): ${e.message}`);
    }
    return e;
  }
  throw new Error(`${what}: đáng lẽ bị chặn (mã ${expectedCode}) nhưng lại thành công`);
}

/** Như expectRejected nhưng đòi đúng HTTP status (dùng khi mã nghiệp vụ không phải hợp đồng, vd 401/403 phân quyền). */
export async function expectStatus(fn, expectedStatus, what) {
  try {
    await fn();
  } catch (e) {
    if (!(e instanceof ApiError)) throw e;
    if (e.status !== expectedStatus) throw new Error(`${what}: mong HTTP ${expectedStatus}, nhận ${e.status}: ${e.message}`);
    return e;
  }
  throw new Error(`${what}: đáng lẽ HTTP ${expectedStatus} nhưng lại thành công`);
}
