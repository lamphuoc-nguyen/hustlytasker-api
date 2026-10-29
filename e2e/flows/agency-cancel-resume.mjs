// AGENCY · huỷ cuối kỳ → "Tiếp tục gói" → gia hạn như cũ; rồi huỷ lần nữa → đổi gói khi đang chờ huỷ.
// Nghiệp vụ: E2E_BILLING_FIX_CHECKLIST bảng §0.1 (Q-E2E-2, chuẩn Stripe/Recurly): huỷ cuối kỳ là ACTIVE + canceledAt
// (Paddle: active + scheduled_change cancel) ⇒ Resume gỡ lịch huỷ, KHÔNG thu tiền, giữ ngày gia hạn (C5); bấm mua khi đang
// chờ huỷ ⇒ 1636 chỉ sang Resume (C6); không có gì để tiếp tục ⇒ 1635; đổi gói khi đang chờ huỷ tự gỡ lịch huỷ (N73, C7).
import { entitlements } from '../lib/account.mjs';
import * as db from '../lib/db.mjs';
import { CODES } from '../lib/features.mjs';
import { assert, assertEq, expectRejected, Flow } from '../lib/report.mjs';
import { billing, expectAccess, paidOrg } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('AGENCY · huỷ → tiếp tục gói → gia hạn · đổi gói khi chờ huỷ');

export async function run(flow, ctx) {
  const o = await paidOrg(flow, ctx, 13, 'Resume Agency', { planCode: 'AGENCY', interval: 'MONTH' });
  const { client, profileId, wsId, paddle, subscriptionId } = o;
  const sub = () => client.get(billing(client, profileId, '/subscription'));
  const events = async () => (await client.get(billing(client, profileId, '/events'))).map((e) => e.type);
  let periodEnd;

  await flow.must('Khách bấm huỷ ⇒ canceledAt, vẫn ACTIVE; Paddle ghi lịch huỷ cuối kỳ', async () => {
    const s = await client.post(billing(client, profileId, '/cancel'));
    assert(s.canceledAt, 'canceledAt trống');
    periodEnd = s.currentPeriodEnd;
    await paddle.scheduleCancel();
    assertEq((await sub()).status, 'ACTIVE', 'status');
  });
  await flow.step('Đang chờ huỷ mà bấm mua ⇒ 1636 (dùng "Tiếp tục gói", không mua chồng)', () =>
    expectRejected(() => client.post(billing(client, profileId, '/checkout'), { planCode: 'AGENCY', billingInterval: 'MONTH', extraSeats: 0 }),
      CODES.BILLING_CANCEL_PENDING_USE_RESUME, 'checkout khi chờ huỷ'));
  await flow.step('Tiếp tục gói ⇒ hết chờ huỷ, ngày gia hạn giữ nguyên, không thu tiền', async () => {
    const before = db.transactionsOf(subscriptionId).length;
    const s = await client.post(billing(client, profileId, '/resume'));
    assertEq(s.canceledAt, null, 'canceledAt');
    assertEq(s.status, 'ACTIVE', 'status');
    assertEq(s.currentPeriodEnd, periodEnd, 'currentPeriodEnd');
    assert((await events()).includes('cancel_revoked'), 'thiếu sự kiện cancel_revoked');
    assertEq(db.transactionsOf(subscriptionId).length, before, 'số giao dịch (Resume không thu tiền)');
  });
  await flow.step('Paddle xác nhận gỡ lịch huỷ (scheduled_change: null) ⇒ không đổi gì', async () => {
    await paddle.unscheduleCancel();
    const s = await sub();
    assertEq(s.canceledAt, null, 'canceledAt');
    assertEq(s.status, 'ACTIVE', 'status');
  });
  await flow.step('Không còn gì để tiếp tục ⇒ 1635', () =>
    expectRejected(() => client.post(billing(client, profileId, '/resume')), CODES.BILLING_NOTHING_TO_RESUME, 'resume lần hai'));
  await flow.step('Kỳ sau Paddle tự gia hạn ⇒ ACTIVE, kỳ mới, sổ tiền thêm một giao dịch', async () => {
    const before = db.transactionsOf(subscriptionId).length;
    await paddle.renew();
    const s = await sub();
    assertEq(s.status, 'ACTIVE', 'status');
    assert(s.currentPeriodEnd > periodEnd, `kỳ mới ${s.currentPeriodEnd} phải sau ${periodEnd}`);
    assertEq(db.transactionsOf(subscriptionId).length, before + 1, 'số giao dịch');
  });

  await flow.must('Huỷ lần nữa (app + Paddle ghi lịch huỷ)', async () => {
    await client.post(billing(client, profileId, '/cancel'));
    await paddle.scheduleCancel();
  });
  await flow.step('Đổi gói khi đang chờ huỷ (lên SCALE) ⇒ tự gỡ lịch huỷ, quyền SCALE ngay', async () => {
    const s = await client.post(billing(client, profileId, '/change-plan'), { planCode: 'SCALE', billingInterval: 'MONTH', extraSeats: 0 });
    assertEq(s.canceledAt, null, 'canceledAt');
    const types = await events();
    assert(types.includes('cancel_revoked') && types.includes('plan_upgraded'), `sự kiện: ${types.join(',')}`);
    assertEq((await entitlements(client, profileId)).planCode, 'SCALE', 'entitlements.planCode');
  });
  await flow.step('Paddle đổi items + gỡ lịch huỷ trong cùng lượt ⇒ SCALE, không còn chờ huỷ', async () => {
    paddle.scheduledCancel = false;
    await paddle.changeItems({ planCode: 'SCALE', interval: 'MONTH', extraSeats: 0, prorationUsd: 180 });
    const s = await sub();
    assertEq(s.planCode, 'SCALE', 'planCode');
    assertEq(s.canceledAt, null, 'canceledAt');
    assertEq(s.status, 'ACTIVE', 'status');
  });
  await expectAccess(flow, client, profileId, wsId, 'ACTIVE');
}
