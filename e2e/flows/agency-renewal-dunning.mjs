// AGENCY · gia hạn tự động + thu tiền hỏng (dunning).
// Nghiệp vụ: D9 (Paddle tự gia hạn, im lặng; thu hỏng ⇒ PAST_DUE, khách GIỮ quyền tới hết kỳ đã trả trong lúc Paddle
// Smart Retries; hết lượt retry ⇒ subscription.canceled), D6 (hết kỳ ⇒ GRACE chỉ-đọc), D7 (sổ tiền đúng số, đúng đồng).
import { entitlements } from '../lib/account.mjs';
import * as db from '../lib/db.mjs';
import { assert, assertEq, Flow } from '../lib/report.mjs';
import { agencyFeatureOpen, billing, expectAccess, paidOrg } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('AGENCY · gia hạn + thu hỏng');

const days = (iso) => (new Date(`${iso}Z`) - Date.now()) / 86_400_000;

export async function run(flow, ctx) {
  const o = await paidOrg(flow, ctx, 4, 'Dunning Agency', { planCode: 'AGENCY', interval: 'MONTH', extraSeats: 3 });
  const { client, profileId, wsId, paddle, subscriptionId } = o;
  const sub = () => client.get(billing(client, profileId, '/subscription'));

  await flow.step('Gia hạn tự động: kỳ mới +1 tháng, giao dịch thứ hai $134 ($119 + 3 × $5)', async () => {
    const before = await sub();
    await paddle.renew();
    const after = await sub();
    assert(days(after.currentPeriodEnd) - days(before.currentPeriodEnd) > 27, `kỳ không lùi ra: ${before.currentPeriodEnd} → ${after.currentPeriodEnd}`);
    assertEq(after.status, 'ACTIVE', 'status');
    const txns = db.transactionsOf(subscriptionId);
    assertEq(JSON.stringify(txns.map((t) => [t.status, t.amount])), JSON.stringify([['COMPLETED', 134], ['COMPLETED', 134]]), 'sổ tiền');
  });

  await flow.step('Thu tiền kỳ sau hỏng ⇒ PAST_DUE, giao dịch FAILED vào sổ', async () => {
    await paddle.paymentFailed();
    assertEq((await sub()).status, 'PAST_DUE', 'status');
    assertEq(db.transactionsOf(subscriptionId).at(-1).status, 'FAILED', 'giao dịch cuối');
  });
  await flow.step('Trong lúc PAST_DUE khách vẫn đủ quyền AGENCY (Paddle đang retry)', async () => {
    const e = await entitlements(client, profileId);
    assertEq(e.status, 'ACTIVE', 'entitlements.status');
    assertEq(e.planCode, 'AGENCY', 'entitlements.planCode');
    assertEq(e.seatLimit, 18, 'seatLimit (15 + 3)');
    assertEq(await agencyFeatureOpen(client, wsId), true, 'ANALYTICS khi PAST_DUE');
  });
  await flow.step('Retry thành công ⇒ ACTIVE lại', async () => {
    await paddle.recover();
    assertEq((await sub()).status, 'ACTIVE', 'status');
  });

  await flow.step('Thu hỏng lần nữa và hết lượt retry ⇒ Paddle huỷ ⇒ CANCELED', async () => {
    await paddle.paymentFailed();
    await paddle.canceled();
    const s = await sub();
    assertEq(s.status, 'CANCELED', 'status');
    assert(s.canceledAt, 'canceledAt trống');
  });
  await expectAccess(flow, client, profileId, wsId, 'ACTIVE');
  await flow.step('⏩ Hết kỳ đã trả (currentPeriodEnd = hôm qua)', () => db.shiftSubscription(subscriptionId, { currentPeriodEnd: -1 }));
  await expectAccess(flow, client, profileId, wsId, 'GRACE');
  await flow.step('Lịch sử có đủ: activated → payment_failed/past_due → payment_completed → canceled', async () => {
    const statuses = (await client.get(billing(client, profileId, '/events?limit=100'))).map((e) => e.toStatus);
    for (const s of ['ACTIVE', 'PAST_DUE', 'CANCELED']) assert(statuses.includes(s), `thiếu chuyển sang ${s}: ${statuses.join(',')}`);
  });
}
