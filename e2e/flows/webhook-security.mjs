// Webhook Paddle — đường tiền vào duy nhất, nên phải chịu được mọi kiểu hỏng/giả mạo.
// Nghiệp vụ: F17 C1 (xác minh Paddle-Signature HMAC, lệch giờ > 300 s ⇒ 401 chống replay; trùng event_id ⇒ ack không xử lý
// lại), D7/D8 (tiền vào không khớp thuê bao nào vẫn ghi sổ để đối chiếu tay), OC A1 / N47-2 (id Paddle THẮNG custom_data —
// custom_data do trình duyệt đặt, không được dùng để huỷ / đổi gói thuê bao của người khác).
import { randomUUID } from 'node:crypto';
import { entitlements, loginAdmin } from '../lib/account.mjs';
import { Client } from '../lib/http.mjs';
import { deliver, PaddleSubscription, sign, waitProcessed } from '../lib/paddle.mjs';
import { assert, assertEq, Flow } from '../lib/report.mjs';
import { billing, paidOrg } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('Webhook Paddle · bảo mật + đối soát');

export async function run(flow, ctx) {
  const victim = await paidOrg(flow, ctx, 10, 'Webhook Victim', { planCode: 'AGENCY', interval: 'MONTH' });
  const hook = new Client(ctx.baseUrl, 'attacker');
  const cancelEvent = victim.paddle.subscriptionEvent('subscription.canceled', { status: 'canceled' });
  const raw = JSON.stringify(cancelEvent);

  const still = async (what) => {
    const s = await victim.client.get(billing(victim.client, victim.profileId, '/subscription'));
    assertEq(s.status, 'ACTIVE', `${what}: thuê bao bị đổi trạng thái`);
  };
  await flow.step('Không có header Paddle-Signature ⇒ 401', async () => {
    assertEq((await deliver(hook, cancelEvent, { signature: null })).status, 401, 'HTTP');
    await still('không chữ ký');
  });
  await flow.step('Ký bằng secret sai ⇒ 401', async () => {
    assertEq((await deliver(hook, cancelEvent, { signature: sign(raw, 'not-the-secret') })).status, 401, 'HTTP');
    await still('secret sai');
  });
  await flow.step('Chữ ký đúng nhưng cũ 10 phút (replay) ⇒ 401', async () => {
    assertEq((await deliver(hook, cancelEvent, { signature: sign(raw, undefined, Math.floor(Date.now() / 1000) - 600) })).status, 401, 'HTTP');
    await still('replay');
  });
  await flow.step('Body bị sửa sau khi ký ⇒ 401', async () => {
    const tampered = { ...cancelEvent, event_id: `evt_e2e_${randomUUID()}` };
    assertEq((await deliver(hook, tampered, { signature: sign(raw) })).status, 401, 'HTTP');
    await still('body bị sửa');
  });
  await flow.step('Body rỗng ⇒ 401 (không phải 500)', async () => {
    const r = await hook.raw('POST', '/api/v1/webhooks/paddle', { rawBody: '', headers: { 'Content-Type': 'application/json', 'Paddle-Signature': sign('') } });
    assert(r.status === 401 || r.status === 400, `HTTP ${r.status}`);
  });

  await flow.step('Giả mạo: thuê bao Paddle KHÁC mang custom_data.subscriptionId của nạn nhân ⇒ bị bỏ qua', async () => {
    const attacker = new PaddleSubscription(ctx.baseUrl, { ourSubscriptionId: victim.subscriptionId, planCode: 'STUDIO', interval: 'MONTH' });
    attacker.status = 'canceled';
    await attacker.send(attacker.subscriptionEvent('subscription.canceled'));
    await attacker.send(attacker.transactionEvent('transaction.payment_failed'));
    await still('giả mạo custom_data');
    assertEq((await entitlements(victim.client, victim.profileId)).planCode, 'AGENCY', 'gói nạn nhân');
  });

  await flow.step('Loại sự kiện không đăng ký (customer.updated) ⇒ ack 200, không đổi gì', async () => {
    const r = await deliver(hook, { event_id: `evt_e2e_${randomUUID()}`, event_type: 'customer.updated', occurred_at: new Date().toISOString(), data: { id: 'ctm_x' } });
    assertEq(r.status, 200, 'HTTP');
    await still('sự kiện lạ');
  });

  // Paddle bắn created/activated/completed gần như cùng lúc (sandbox 2026-09-10: 5 sự kiện trong vài giây). Mọi sự kiện
  // phải được xử lý — sự kiện thua cuộc đua OptimisticLock mà nằm chờ sweep (≥ 1 giờ) thì một subscription.canceled /
  // past_due tới đúng lúc đó sẽ trễ cả giờ.
  await flow.step('Paddle bắn dồn 3 sự kiện cùng lúc ⇒ cả 3 được xử lý trong 10 s', async () => {
    const owner = victim.client;
    const co = await owner.post('/api/v1/profiles', { name: `Burst ${ctx.runId}` });
    const c = await owner.post(billing(owner, co.id, '/checkout'), { planCode: 'STUDIO', billingInterval: 'MONTH', extraSeats: 0 });
    const burst = new PaddleSubscription(ctx.baseUrl, { ourSubscriptionId: c.subscriptionId, planCode: 'STUDIO', interval: 'MONTH' });
    const events = [burst.subscriptionEvent('subscription.created'), burst.subscriptionEvent('subscription.activated'), burst.transactionEvent('transaction.completed')];
    await Promise.all(events.map((e) => burst.send(e, { wait: false })));
    const late = [];
    for (const e of events) await waitProcessed(e.event_id, 10_000).catch(() => late.push(e.event_type));
    assert(late.length === 0, `chưa xử lý sau 10 s (chờ sweep ≥ 1 giờ): ${late.join(', ')}`);
  });

  let orphanTxn;
  await flow.step('Tiền vào cho thuê bao không ai biết ⇒ vẫn ghi sổ, chờ đối chiếu tay', async () => {
    const orphan = new PaddleSubscription(ctx.baseUrl, { ourSubscriptionId: randomUUID(), planCode: 'SCALE', interval: 'MONTH' });
    const ev = orphan.transactionEvent('transaction.completed');
    orphanTxn = ev.data.id;
    await orphan.send(ev);
  });
  await flow.step('Admin thấy giao dịch chưa khớp trong danh sách đối chiếu', async () => {
    const admin = await loginAdmin(ctx);
    const list = await admin.client.get('/api/v1/admin/billing/transactions/unmatched');
    const row = list.find((t) => JSON.stringify(t).includes(orphanTxn));
    assert(row, `không thấy ${orphanTxn} trong unmatched (${list.length} dòng)`);
    assert(String(row.amount) === '299' || Number(row.amount) === 299, `amount = ${row.amount}`);
  });
}
