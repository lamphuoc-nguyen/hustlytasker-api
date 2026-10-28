// STUDIO · dùng thử → hết thử → GRACE chỉ-đọc → LOCKED → trả tiền mở lại.
// Nghiệp vụ: D3.1 (TRIAL là trạng thái), D3.2 (trần riêng khi thử, không thẻ), D6 (hết hạn ⇒ chỉ-đọc 30 ngày rồi khoá,
// không bao giờ tự xoá), AF A1.7 (mỗi NGƯỜI thử một lần), "trang gói phải mở cả khi LOCKED — đường duy nhất để mở khoá".
import { entitlements, subscribe } from '../lib/account.mjs';
import * as db from '../lib/db.mjs';
import { CODES } from '../lib/features.mjs';
import { assert, assertEq, expectRejected, Flow } from '../lib/report.mjs';
import { billing, expectAccess, ownerOrg, workspace } from '../lib/scenario.mjs';
import { randomUUID } from 'node:crypto';

export const createFlow = () => new Flow('STUDIO · dùng thử → GRACE → LOCKED → mua');

export async function run(flow, ctx) {
  const { client, profileId } = await ownerOrg(flow, ctx, 1, 'Trial Studio');

  const trial = await flow.must('Bắt đầu dùng thử Studio 14 ngày, không thẻ', async () => {
    const s = await client.post(billing(client, profileId, '/trial'), { planCode: 'STUDIO', billingInterval: 'MONTH' });
    assertEq(s.status, 'TRIALING', 'status');
    const days = (new Date(`${s.trialEndsAt}Z`) - Date.now()) / 86_400_000;
    assert(days > 13.5 && days <= 14.01, `trialEndsAt cách ${days.toFixed(2)} ngày, mong 14`);
    return s;
  });
  await flow.step('Khi thử: trần dung lượng riêng 100 GB (không phải 250 GB của gói)', async () => {
    const e = await entitlements(client, profileId);
    assertEq(e.trialing, true, 'trialing');
    assertEq(e.storageLimitBytes, 100_000_000_000, 'storageLimitBytes khi thử');
  });
  const wsId = await workspace(flow, client, profileId, 'Trial Studio');
  await flow.step('Khi thử: upload 150 GB bị chặn bởi trần thử (1274)', async () => {
    await expectRejected(() => client.post('/api/v1/review/uploads/initiate',
      { workspaceId: wsId, fileName: 'big.mp4', mimeType: 'video/mp4', sizeBytes: 150e9 }, { 'Idempotency-Key': randomUUID() }),
    CODES.BILLING_STORAGE_CAP_EXCEEDED, 'upload 150 GB khi thử');
  });
  await flow.step('Mỗi người chỉ thử một lần — tổ chức thứ hai của cùng chủ bị từ chối (1340)', async () => {
    const other = await client.post('/api/v1/profiles', { name: `Trial Studio 2 ${ctx.runId}` });
    await expectRejected(() => client.post(billing(client, other.id, '/trial'), { planCode: 'AGENCY', billingInterval: 'MONTH' }),
      CODES.BILLING_TRIAL_ALREADY_USED, 'thử lần hai');
  });
  await expectAccess(flow, client, profileId, wsId, 'ACTIVE');

  await flow.step('⏩ Hết 14 ngày thử (trialEndsAt = hôm qua)', () => db.shiftSubscription(trial.id, { trialEndsAt: -1 }));
  await expectAccess(flow, client, profileId, wsId, 'GRACE');
  await flow.step('GRACE kéo dài 30 ngày sau mốc hết hạn', async () => {
    const e = await entitlements(client, profileId);
    const days = (new Date(`${e.graceEndsAt}Z`) - Date.now()) / 86_400_000;
    assert(days > 28 && days < 30, `graceEndsAt cách ${days.toFixed(2)} ngày, mong ~29`);
  });

  await flow.step('⏩ Qua hết 30 ngày GRACE (trialEndsAt = 31 ngày trước)', () => db.shiftSubscription(trial.id, { trialEndsAt: -31 }));
  await expectAccess(flow, client, profileId, wsId, 'LOCKED');

  await subscribe(flow, ctx, client, profileId, { planCode: 'STUDIO', interval: 'MONTH' });
  await expectAccess(flow, client, profileId, wsId, 'ACTIVE');
  await flow.step('D6: khoá không xoá — khách CRM tạo lúc thử vẫn còn sau khi mở khoá', async () => {
    const clients = await client.get(`/api/v1/workspaces/${wsId}/crm/clients`);
    const list = Array.isArray(clients) ? clients : clients?.content ?? clients?.items ?? [];
    assert(list.length >= 1, `không còn khách CRM nào: ${JSON.stringify(clients).slice(0, 200)}`);
  });
  await flow.step('Lịch sử thuê bao: trial_started → checkout_started → (webhook) ACTIVE', async () => {
    const events = await client.get(billing(client, profileId, '/events'));
    const types = events.map((e) => e.type);
    for (const t of ['trial_started', 'checkout_started']) assert(types.includes(t), `thiếu sự kiện ${t}: ${types.join(',')}`);
    assert(events.some((e) => e.source === 'WEBHOOK' && e.toStatus === 'ACTIVE'), `không có sự kiện WEBHOOK → ACTIVE: ${types.join(',')}`);
  });
}
