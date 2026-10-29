// SCALE · huỷ cuối kỳ → hết kỳ → GRACE → LOCKED → mua lại.
// Nghiệp vụ: D9 (huỷ hiệu lực CUỐI KỲ, dùng nốt kỳ đã trả), D6 (hết ⇒ chỉ-đọc 30 ngày ⇒ khoá, không xoá),
// SubscriptionServiceImpl.createCheckout ("đã huỷ / hết hạn: checkout lại là hợp lệ") — mua lại sinh một thuê bao Paddle MỚI.
import { checkout, entitlements, waitForEntitlements } from '../lib/account.mjs';
import * as db from '../lib/db.mjs';
import { PaddleSubscription } from '../lib/paddle.mjs';
import { assert, assertEq, Flow } from '../lib/report.mjs';
import { billing, expectAccess, paidOrg } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('SCALE · huỷ → GRACE → LOCKED → mua lại');

export async function run(flow, ctx) {
  const o = await paidOrg(flow, ctx, 5, 'Cancel Scale', { planCode: 'SCALE', interval: 'YEAR' });
  const { client, profileId, wsId, paddle, subscriptionId } = o;

  await flow.step('Khách bấm huỷ trong app ⇒ ghi canceledAt, vẫn ACTIVE tới hết năm đã trả', async () => {
    const s = await client.post(billing(client, profileId, '/cancel'));
    assert(s.canceledAt, 'canceledAt trống');
    const e = await entitlements(client, profileId);
    assertEq(e.status, 'ACTIVE', 'entitlements.status');
    assert(e.daysLeft >= 364, `daysLeft = ${e.daysLeft}`);
  });
  await flow.step('Paddle xác nhận lịch huỷ (scheduled_change: cancel) — thuê bao không đổi trạng thái', async () => {
    await paddle.scheduleCancel();
    assertEq((await client.get(billing(client, profileId, '/subscription'))).status, 'ACTIVE', 'status');
  });
  await flow.step('Tới mốc huỷ: subscription.canceled ⇒ CANCELED', async () => {
    await paddle.canceled();
    assertEq((await client.get(billing(client, profileId, '/subscription'))).status, 'CANCELED', 'status');
  });
  await expectAccess(flow, client, profileId, wsId, 'ACTIVE');

  await flow.step('⏩ Hết năm đã trả (currentPeriodEnd = hôm qua)', () => db.shiftSubscription(subscriptionId, { currentPeriodEnd: -1 }));
  await expectAccess(flow, client, profileId, wsId, 'GRACE');
  await flow.step('⏩ Hết 30 ngày GRACE', () => db.shiftSubscription(subscriptionId, { currentPeriodEnd: -31, graceEndsAt: null }));
  await expectAccess(flow, client, profileId, wsId, 'LOCKED');

  const co = await checkout(flow, client, profileId, { planCode: 'SCALE', interval: 'MONTH' });
  await flow.step('Checkout lại dùng chính thuê bao cũ (không tạo bản ghi thứ hai)', () => assertEq(co.subscriptionId, subscriptionId, 'subscriptionId'));
  await flow.step('Paddle tạo thuê bao MỚI (id sub_ mới) và báo thanh toán xong', async () => {
    const again = new PaddleSubscription(ctx.baseUrl, { ourSubscriptionId: co.subscriptionId, planCode: 'SCALE', interval: 'MONTH' });
    await again.activate();
  });
  await flow.step('Mua lại sau khi khoá ⇒ ACTIVE SCALE, mở khoá', () =>
    waitForEntitlements(client, profileId, (e) => e.status === 'ACTIVE' && e.planCode === 'SCALE', 5000));
  // N71 (checklist C4): id sub_ cũ đã vào lịch sử lúc checkout lại ⇒ sự kiện trễ của nó được ack mà không đụng thuê bao mới.
  await flow.step('Sự kiện trễ của thuê bao Paddle CŨ bị bỏ qua — thuê bao mới vẫn ACTIVE', async () => {
    await paddle.send(paddle.subscriptionEvent('subscription.updated'));
    const s = await client.get(billing(client, profileId, '/subscription'));
    assertEq(s.status, 'ACTIVE', 'status');
    assertEq(s.canceledAt, null, 'canceledAt');
  });
  await expectAccess(flow, client, profileId, wsId, 'ACTIVE');
}
