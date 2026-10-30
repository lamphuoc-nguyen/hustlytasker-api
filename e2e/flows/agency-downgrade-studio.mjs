// AGENCY → STUDIO · hạ gói — "nhánh nguy hiểm nhất" của F17.
// Nghiệp vụ: D9 (xuống gói áp CUỐI KỲ), H24 (Paddle đổi items NGAY nên planCode đi theo Paddle, còn QUYỀN giữ ở gói cũ
// tới hết kỳ đã trả — retainedPlanCode/effectivePlanFrom), D6 (vượt trần sau khi hạ chỉ khoá thêm, không xoá).
import { entitlements } from '../lib/account.mjs';
import * as db from '../lib/db.mjs';
import { Flow, assert, assertEq } from '../lib/report.mjs';
import { agencyFeatureOpen, billing, paidOrg } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('AGENCY → STUDIO · hạ gói cuối kỳ');

export async function run(flow, ctx) {
  const o = await paidOrg(flow, ctx, 3, 'Downgrade Agency', { planCode: 'AGENCY', interval: 'MONTH' });
  const { client, profileId, wsId, paddle, subscriptionId } = o;

  await flow.must('Hạ xuống STUDIO/tháng (POST change-plan)', async () => {
    await client.post(billing(client, profileId, '/change-plan'), { planCode: 'STUDIO', billingInterval: 'MONTH', extraSeats: 0 });
  });
  await flow.step('Ngay sau khi hạ: quyền vẫn AGENCY (đã trả trọn kỳ), KPI vẫn mở', async () => {
    const e = await entitlements(client, profileId);
    assertEq(e.planCode, 'AGENCY', 'entitlements.planCode');
    assertEq(e.seatLimit, 15, 'seatLimit');
    assertEq(await agencyFeatureOpen(client, wsId), true, 'ANALYTICS');
  });
  await flow.step('Lịch sử ghi plan_downgrade_scheduled; giữ quyền AGENCY tới hết kỳ', async () => {
    const events = await client.get(billing(client, profileId, '/events'));
    assert(events.some((e) => e.type === 'plan_downgrade_scheduled'), `thiếu plan_downgrade_scheduled: ${events.map((e) => e.type).join(',')}`);
    const s = await client.get(billing(client, profileId, '/subscription'));
    assertEq(s.retainedPlanCode, 'AGENCY', 'retainedPlanCode');
    assert(s.effectivePlanFrom, 'effectivePlanFrom trống');
  });
  await flow.step('Paddle đổi items sang STUDIO ngay (subscription.updated) — quyền VẪN giữ AGENCY', async () => {
    await paddle.changeItems({ planCode: 'STUDIO', interval: 'MONTH', extraSeats: 0 });
    const s = await client.get(billing(client, profileId, '/subscription'));
    assertEq(s.planCode, 'STUDIO', 'subscription.planCode theo Paddle');
    const e = await entitlements(client, profileId);
    assertEq(e.planCode, 'AGENCY', 'entitlements.planCode trước cuối kỳ');
    assertEq(await agencyFeatureOpen(client, wsId), true, 'ANALYTICS trước cuối kỳ');
  });

  await flow.step('⏩ Tới cuối kỳ đã trả (effectivePlanFrom = hôm qua)', () => db.shiftSubscription(subscriptionId, { effectivePlanFrom: -1 }));
  await flow.step('Sau cuối kỳ: quyền STUDIO — 5 ghế, 5 hoá đơn/tháng, KPI bị chặn 1272', async () => {
    const e = await entitlements(client, profileId);
    assertEq(e.planCode, 'STUDIO', 'entitlements.planCode');
    assertEq(e.status, 'ACTIVE', 'entitlements.status');
    assertEq(e.seatLimit, 5, 'seatLimit');
    assertEq(e.invoicesPerMonth, 5, 'invoicesPerMonth');
    assertEq(await agencyFeatureOpen(client, wsId), false, 'ANALYTICS sau cuối kỳ');
  });
  await flow.step('Gia hạn kỳ mới theo giá Studio $35', async () => {
    await paddle.renew();
    const txns = db.transactionsOf(subscriptionId);
    assertEq(txns.at(-1).amount, 35, 'giao dịch gia hạn');
  });
}
