// Ngoài giỏ hàng: GIFT CODE và OVERRIDE ENTERPRISE (admin hệ thống).
// Nghiệp vụ: Q-A2-2 (code tặng/thử: một mã lỗi cho mọi lý do để chặn dò; mỗi tổ chức nhập một lần; không cộng dồn lên
// thuê bao Paddle đang chạy), Q-A2-4 / D4 (override là trần THAY THẾ, note bắt buộc, until rỗng = vĩnh viễn; Enterprise
// = override tay trên một trong ba gói, không phải gói thứ tư), "chỉ webhook đổi trạng thái" có hai ngoại lệ ghi sổ: CODE và ADMIN.
import { entitlements, loginAdmin } from '../lib/account.mjs';
import * as db from '../lib/db.mjs';
import { CODES } from '../lib/features.mjs';
import { assert, assertEq, expectRejected, expectStatus, Flow } from '../lib/report.mjs';
import { agencyFeatureOpen, billing, ownerOrg, paidOrg, workspace } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('Gift code + override Enterprise');

const ADMIN = '/api/v1/admin/billing';

export async function run(flow, ctx) {
  const gifted = await ownerOrg(flow, ctx, 8, 'Gift Code Org');
  const admin = await flow.must('Admin hệ thống đăng nhập', () => loginAdmin(ctx));

  await flow.step('Người thường không gọi được API admin (403)', async () => {
    await expectStatus(() => gifted.client.post(`${ADMIN}/codes`, { planCode: 'AGENCY', durationDays: 30, note: 'hack' }), 403, 'tạo code bởi người thường');
  });
  const code = await flow.must('Admin phát code AGENCY 30 ngày, 1 lượt', async () => {
    const c = await admin.client.post(`${ADMIN}/codes`, { planCode: 'AGENCY', durationDays: 30, maxUses: 1, note: 'e2e quà tặng' });
    assert(/^[A-Z2-9]{12}$/.test(c.code), `code lạ: ${c.code}`);
    return c;
  });
  await flow.step('Nhập code (gõ chữ thường) ⇒ ACTIVE AGENCY ~30 ngày, không qua Paddle', async () => {
    const s = await gifted.client.post(billing(gifted.client, gifted.profileId, '/redeem'), { code: code.code.toLowerCase() });
    assertEq(s.status, 'ACTIVE', 'status');
    assertEq(s.planCode, 'AGENCY', 'planCode');
    const e = await entitlements(gifted.client, gifted.profileId);
    assert(e.daysLeft >= 29 && e.daysLeft <= 30, `daysLeft = ${e.daysLeft}`);
    const events = await gifted.client.get(billing(gifted.client, gifted.profileId, '/events'));
    assert(events.some((x) => x.type === 'code_redeemed' && x.source === 'CODE'), 'thiếu sự kiện code_redeemed (CODE)');
  });
  const giftedWs = await workspace(flow, gifted.client, gifted.profileId, 'Gift Code Org');
  await flow.step('Tổ chức nhận quà dùng được chức năng Agency (KPI)', async () => {
    assertEq(await agencyFeatureOpen(gifted.client, giftedWs), true, 'ANALYTICS');
  });
  await flow.step('Code nhiều lượt: nhập lần hai CỘNG DỒN thêm ngày; cùng tổ chức nhập lại cùng code ⇒ 1280', async () => {
    const multi = await admin.client.post(`${ADMIN}/codes`, { planCode: 'AGENCY', durationDays: 10, maxUses: 3, note: 'e2e nhiều lượt' });
    await gifted.client.post(billing(gifted.client, gifted.profileId, '/redeem'), { code: multi.code });
    const e = await entitlements(gifted.client, gifted.profileId);
    assert(e.daysLeft >= 39 && e.daysLeft <= 40, `daysLeft sau khi cộng 10 ngày = ${e.daysLeft}`);
    await expectRejected(() => gifted.client.post(billing(gifted.client, gifted.profileId, '/redeem'), { code: multi.code }),
      CODES.BILLING_CODE_ALREADY_REDEEMED, 'nhập lại code');
  });

  const paid = await paidOrg(flow, ctx, 9, 'Enterprise Org', { planCode: 'STUDIO', interval: 'MONTH' });
  await flow.step('Code đã hết lượt / code bịa ⇒ cùng một mã 1279 (chặn dò)', async () => {
    const other = await paid.client.post('/api/v1/profiles', { name: `Enterprise Spare ${ctx.runId}` });
    await expectRejected(() => paid.client.post(billing(paid.client, other.id, '/redeem'), { code: code.code }), CODES.BILLING_CODE_INVALID, 'code hết lượt');
    await expectRejected(() => paid.client.post(billing(paid.client, other.id, '/redeem'), { code: 'ZZZZ2222ZZZZ' }), CODES.BILLING_CODE_INVALID, 'code bịa');
  });
  await flow.step('Code bị thu hồi ⇒ 1279', async () => {
    const c = await admin.client.post(`${ADMIN}/codes`, { planCode: 'SCALE', durationDays: 7, maxUses: 5, note: 'e2e thu hồi' });
    await admin.client.post(`${ADMIN}/codes/${c.id}/revoke`);
    const other = await paid.client.post('/api/v1/profiles', { name: `Enterprise Spare 2 ${ctx.runId}` });
    await expectRejected(() => paid.client.post(billing(paid.client, other.id, '/redeem'), { code: c.code }), CODES.BILLING_CODE_INVALID, 'code đã thu hồi');
  });
  await flow.step('Đang trả tiền qua Paddle thì không nhập code cộng dồn được (1281)', async () => {
    const c = await admin.client.post(`${ADMIN}/codes`, { planCode: 'SCALE', durationDays: 30, note: 'e2e cộng dồn' });
    await expectRejected(() => paid.client.post(billing(paid.client, paid.profileId, '/redeem'), { code: c.code }),
      CODES.BILLING_INVALID_PLAN_CHANGE, 'code trên thuê bao Paddle');
  });

  await flow.step('Override thiếu note bị từ chối (400)', async () => {
    await expectStatus(() => admin.client.put(`${ADMIN}/subscriptions/${paid.subscriptionId}/override`, { seats: 50 }), 400, 'override không note');
  });
  await flow.step('Admin cấp override Enterprise vĩnh viễn: 50 ghế, 5 TB — THAY THẾ trần Studio', async () => {
    await admin.client.put(`${ADMIN}/subscriptions/${paid.subscriptionId}/override`, { seats: 50, storageBytes: 5e12, note: 'e2e Enterprise' });
    const e = await entitlements(paid.client, paid.profileId);
    assertEq(e.seatLimit, 50, 'seatLimit');
    assertEq(e.storageLimitBytes, 5e12, 'storageLimitBytes');
    assertEq(e.planCode, 'STUDIO', 'planCode (override không đổi gói)');
  });
  await flow.step('Admin xem được thuê bao của tổ chức', async () => {
    const s = await admin.client.get(`${ADMIN}/profiles/${paid.profileId}/subscription`);
    assertEq(s.hasOverride, true, 'hasOverride');
  });
  await flow.step('⏩ Override có hạn đã qua ⇒ trần quay về Studio (5 ghế)', async () => {
    db.shiftSubscription(paid.subscriptionId, { overrideUntil: -1 });
    assertEq((await entitlements(paid.client, paid.profileId)).seatLimit, 5, 'seatLimit sau khi override hết hạn');
  });
  await flow.step('Gỡ override ⇒ trần gói', async () => {
    await admin.client.del(`${ADMIN}/subscriptions/${paid.subscriptionId}/override`);
    const e = await entitlements(paid.client, paid.profileId);
    assertEq(e.seatLimit, 5, 'seatLimit');
    assertEq(e.storageLimitBytes, 250e9, 'storageLimitBytes');
  });
}
