// Luồng STUDIO: đăng ký → tổ chức → DÙNG THỬ 14 ngày (không thẻ) → checkout tháng → webhook kích hoạt →
// thao tác các chức năng gói Studio có, và bị CHẶN đúng mã ở các chức năng chỉ Agency+ mới có.
import { createOrganization, registerOwner, subscribe } from '../lib/account.mjs';
import { CODES, exerciseFeatures, prepareWorkspace } from '../lib/features.mjs';
import { assert, assertEq, expectRejected, Flow } from '../lib/report.mjs';

export const createFlow = () => new Flow('STUDIO');

export async function run(flow, ctx) {
  const { client } = await registerOwner(flow, ctx, 'STUDIO');
  const profileId = await createOrganization(flow, client, `E2E Studio ${ctx.runId}`);

  await flow.step('Tổ chức mới chưa có gói ⇒ LOCKED, không tính năng nào', async () => {
    const e = await client.get(`/api/v1/profiles/${profileId}/billing/entitlements`);
    assertEq(e.status, 'LOCKED', 'status');
    assertEq(e.features.length, 0, 'số tính năng');
  });
  await flow.step('Tổ chức LOCKED không tạo được workspace', async () => {
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/workspaces`, { name: 'Locked WS' }), CODES.BILLING_LOCKED, 'tạo workspace khi LOCKED');
  });

  await flow.must('Bắt đầu dùng thử Studio (POST billing/trial)', async () => {
    const s = await client.post(`/api/v1/profiles/${profileId}/billing/trial`, { planCode: 'STUDIO', billingInterval: 'MONTH' });
    assertEq(s.status, 'TRIALING', 'subscription.status');
    const e = await client.get(`/api/v1/profiles/${profileId}/billing/entitlements`);
    assertEq(e.trialing, true, 'entitlements.trialing');
    assertEq(e.planCode, 'STUDIO', 'entitlements.planCode');
  });
  await flow.step('Dùng thử lần hai bị từ chối', async () => {
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/billing/trial`, { planCode: 'AGENCY', billingInterval: 'MONTH' }),
      CODES.BILLING_SUBSCRIPTION_ALREADY_EXISTS, 'trial lần hai');
  });
  await flow.step('Checkout Studio vượt trần ghế (5 + 6 > 10) bị từ chối', async () => {
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/billing/checkout`, { planCode: 'STUDIO', billingInterval: 'MONTH', extraSeats: 6 }),
      CODES.BILLING_SEAT_CAP_EXCEEDED, 'checkout +6 ghế');
  });

  const { ent } = await subscribe(flow, ctx, client, profileId, { planCode: 'STUDIO', interval: 'MONTH' });
  await flow.step('Hạn mức Studio: 5 ghế · 250 GB · 5 hoá đơn/tháng · 10 khách cổng · 1 tổ chức', async () => {
    assertEq(ent.seatLimit, 5, 'seatLimit');
    assertEq(ent.storageLimitBytes, 250_000_000_000, 'storageLimitBytes');
    assertEq(ent.invoicesPerMonth, 5, 'invoicesPerMonth');
    assertEq(ent.portalClients, 10, 'portalClients');
    assertEq(ent.profilesIncluded, 1, 'profilesIncluded');
    for (const f of ['PAYROLL_EXPORT', 'FINANCE_SUITE', 'CLIENT_INTAKE', 'MCP', 'VERSION_COMPARE', 'ANALYTICS']) {
      assert(!ent.features.includes(f), `Studio không được có ${f}`);
    }
  });
  await flow.step('Studio không gom được tổ chức thứ hai vào pool (1 tổ chức)', async () => {
    const second = await client.post('/api/v1/profiles', { name: `E2E Studio phụ ${ctx.runId}` });
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/billing/pool/members`, { profileId: second.id }),
      CODES.BILLING_POOL_FULL, 'gắn tổ chức thứ hai');
  });

  const ws = await prepareWorkspace(flow, ctx, client, profileId, 'Studio');
  await exerciseFeatures(flow, ctx, client, profileId, ws, 'STUDIO');
}
