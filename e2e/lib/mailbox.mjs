// "Hộp thư" của e2e: với EMAIL_MOCK=true, NoOpEmailServiceImpl không gửi thư mà ghi link/OTP ra log
// (`[DEV EMAIL - NOT SENT] Verify link for <email> => <url>`). Runner chuyển stdout của API vào một file;
// ở đây đọc file đó, chờ tới khi dòng của đúng email xuất hiện (gửi thư chạy @Async).
import { readFile } from 'node:fs/promises';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const escape = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

export async function waitForLogLine(logFile, pattern, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const text = await readFile(logFile, 'utf8').catch(() => '');
    const m = text.match(pattern);
    if (m) return m;
    await sleep(250);
  }
  throw new Error(`không thấy trong ${logFile} sau ${timeoutMs} ms: ${pattern}`);
}

export async function verifyLinkFor(logFile, email) {
  const m = await waitForLogLine(logFile, new RegExp(`Verify link for ${escape(email)} => (\\S+)`));
  return m[1];
}
