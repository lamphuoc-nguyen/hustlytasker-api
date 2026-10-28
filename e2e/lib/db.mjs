// Truy cập DB e2e (container hustlytasker-e2e-db) cho hai việc API không làm được:
//   1) "du hành thời gian" — dời mốc hết hạn của thuê bao về quá khứ để đi qua hết thử → GRACE → LOCKED, hạ gói
//      tới cuối kỳ (H24)... mà không phải chờ 14/30 ngày. Quyền được DẪN XUẤT từ các mốc này mỗi lần đọc
//      (EntitlementsCalculator), nên không cần cron chạy.
//   2) soi sổ tiền (GatewayTransaction) — không có API người dùng nào trả nó.
// JVM chạy TZ=UTC và container Postgres cũng UTC ⇒ LOCALTIMESTAMP cùng hệ quy chiếu với LocalDateTime của app.
import { spawnSync } from 'node:child_process';

const CONTAINER = process.env.E2E_DB_CONTAINER ?? 'hustlytasker-e2e-db';

export function sql(query) {
  // -q: không in thẻ lệnh ("UPDATE 1") lẫn vào kết quả RETURNING.
  const r = spawnSync('docker', ['exec', '-i', CONTAINER, 'psql', '-q', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'hustlytasker_e2e',
    '-At', '-F', '\t'], { input: query, encoding: 'utf8' });
  if (r.status !== 0) throw new Error(`psql lỗi: ${r.stderr || r.stdout}`);
  return r.stdout.trim() ? r.stdout.trim().split('\n').map((line) => line.split('\t')) : [];
}

const lit = (s) => `'${String(s).replace(/'/g, "''")}'`;

/**
 * Đặt các mốc của một thuê bao theo số ngày so với "bây giờ" (âm = quá khứ). Chỉ cột được truyền mới đổi.
 * Cột: trialEndsAt, currentPeriodEnd, graceEndsAt, effectivePlanFrom, overrideUntil.
 */
export function shiftSubscription(subscriptionId, daysFromNow) {
  const sets = Object.entries(daysFromNow).map(([col, days]) =>
    days === null ? `"${col}" = NULL` : `"${col}" = LOCALTIMESTAMP + (${Number(days)} * interval '1 day')`);
  const rows = sql(`UPDATE "PlanSubscription" SET ${sets.join(', ')} WHERE id = ${lit(subscriptionId)} RETURNING id;`);
  if (rows.length !== 1) throw new Error(`không thấy PlanSubscription ${subscriptionId}`);
}

export function transactionsOf(subscriptionId) {
  return sql(`SELECT status, amount::text, currency, "providerTransactionId" FROM "GatewayTransaction"
              WHERE "subscriptionId" = ${lit(subscriptionId)} ORDER BY "occurredAt", "createdAt";`)
    .map(([status, amount, currency, txnId]) => ({ status, amount: Number(amount), currency, txnId }));
}

export function webhookProcessed(eventId) {
  const rows = sql(`SELECT ("processedAt" IS NOT NULL)::text FROM "WebhookEvent" WHERE id = ${lit(eventId)};`);
  return rows.length ? rows[0][0] === 'true' : null;
}
