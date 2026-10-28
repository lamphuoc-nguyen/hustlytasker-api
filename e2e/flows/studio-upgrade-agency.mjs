// STUDIO → AGENCY · nâng gói giữa kỳ.
// Nghiệp vụ: D9 (lên gói = quyền mới NGAY, proration do Paddle tính), H22 (custom_data không bao giờ đổi sau checkout —
// webhook subscription.updated của chính lượt nâng mang custom_data.planCode = STUDIO cũ; gói phải lấy theo items).
import { entitlements } from '../lib/account.mjs';
import * as db from '../lib/db.mjs';
import { CODES } from '../lib/features.mjs';
import { assert, assertEq, expectRejected, Flow } from '../lib/report.mjs';
import { agencyFeatureOpen, billing, paidOrg } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('STUDIO → AGENCY · nâng gói');

export async function run(flow, ctx) {
  const o = await paidOrg(flow, ctx, 2, 'Upgrade Studio', { planCode: 'STUDIO', interval: 'MONTH' });
  const { client, profileId, wsId, paddle, subscriptionId } = o;

  await flow.step('Studio: phân tích KPI bị chặn (1272)', async () => {
    assertEq(await agencyFeatureOpen(client, wsId), false, 'ANALYTICS mở trên Studio');
  });
  await flow.step('Nâng gói vượt trần ghế của gói đích (15 + 11 > 25) bị từ chối', async () => {
    await expectRejected(() => client.post(billing(client, profileId, '/change-plan'), { planCode: 'AGENCY', billingInterval: 'MONTH', extraSeats: 11 }),
      CODES.BILLING_SEAT_CAP_EXCEEDED, 'nâng gói +11 ghế');
  });
  await flow.must('Nâng lên AGENCY/tháng (POST change-plan)', async () => {
    const s = await client.post(billing(client, profileId, '/change-plan'), { planCode: 'AGENCY', billingInterval: 'MONTH', extraSeats: 0 });
    assertEq(s.planCode, 'AGENCY', 'planCode ngay sau change-plan');
  });
  await flow.step('Quyền AGENCY mở NGAY, không chờ webhook: KPI dùng được, 15 ghế, 3 tổ chức', async () => {
    const e = await entitlements(client, profileId);
    assertEq(e.planCode, 'AGENCY', 'entitlements.planCode');
    assertEq(e.seatLimit, 15, 'seatLimit');
    assertEq(e.profilesIncluded, 3, 'profilesIncluded');
    assertEq(await agencyFeatureOpen(client, wsId), true, 'ANALYTICS sau khi nâng');
  });
  await flow.step('Paddle xác nhận: subscription.updated (items AGENCY, custom_data vẫn STUDIO) + giao dịch proration', async () => {
    await paddle.changeItems({ planCode: 'AGENCY', interval: 'MONTH', extraSeats: 0, prorationUsd: 84 });
  });
  await flow.step('H22: webhook mang custom_data cũ KHÔNG ghi đè ngược gói về STUDIO', async () => {
    const s = await client.get(billing(client, profileId, '/subscription'));
    assertEq(s.planCode, 'AGENCY', 'subscription.planCode sau webhook');
    const e = await entitlements(client, profileId);
    assertEq(e.planCode, 'AGENCY', 'entitlements.planCode sau webhook');
  });
  await flow.step('Sổ tiền: giao dịch mua Studio $35 + proration $84', async () => {
    const amounts = db.transactionsOf(subscriptionId).map((t) => t.amount);
    assertEq(JSON.stringify(amounts), JSON.stringify([35, 84]), 'các khoản COMPLETED');
  });
  await flow.step('Lịch sử ghi plan_upgraded (USER) trước xác nhận WEBHOOK', async () => {
    const events = await client.get(billing(client, profileId, '/events'));
    assert(events.some((e) => e.type === 'plan_upgraded' && e.source === 'USER'), `thiếu plan_upgraded: ${events.map((e) => e.type).join(',')}`);
  });
}
