// Luồng AGENCY: đăng ký → tổ chức → checkout THÁNG kèm 2 ghế mua thêm (không qua dùng thử) → webhook kích hoạt →
// thao tác đủ chức năng Agency (gồm 4 thứ Studio bị chặn) → gom 3 tổ chức vào pool → huỷ cuối kỳ.
import { createOrganization, registerOwner, subscribe } from '../lib/account.mjs';
import { CODES, exerciseFeatures, prepareWorkspace } from '../lib/features.mjs';
import { assert, assertEq, expectRejected, Flow } from '../lib/report.mjs';

export const createFlow = () => new Flow('AGENCY');

export async function run(flow, ctx) {
  const { client } = await registerOwner(flow, ctx, 'AGENCY');
  const profileId = await createOrganization(flow, client, `E2E Agency ${ctx.runId}`);

  await flow.step('Checkout Agency vượt trần ghế (15 + 11 > 25) bị từ chối', async () => {
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/billing/checkout`, { planCode: 'AGENCY', billingInterval: 'MONTH', extraSeats: 11 }),
      CODES.BILLING_SEAT_CAP_EXCEEDED, 'checkout +11 ghế');
  });

  const { ent } = await subscribe(flow, ctx, client, profileId, { planCode: 'AGENCY', interval: 'MONTH', extraSeats: 2 });
  await flow.step('Hạn mức Agency: 15 + 2 ghế mua thêm · 1 TB · hoá đơn/khách cổng không giới hạn · 3 tổ chức', async () => {
    assertEq(ent.seatLimit, 17, 'seatLimit');
    assertEq(ent.storageLimitBytes, 1_000_000_000_000, 'storageLimitBytes');
    assertEq(ent.invoicesPerMonth, null, 'invoicesPerMonth');
    assertEq(ent.portalClients, null, 'portalClients');
    assertEq(ent.profilesIncluded, 3, 'profilesIncluded');
    for (const f of ['PAYROLL_EXPORT', 'FINANCE_SUITE', 'CLIENT_INTAKE', 'MCP', 'VERSION_COMPARE', 'ANALYTICS']) {
      assert(ent.features.includes(f), `Agency phải có ${f}`);
    }
  });
  await flow.step('Checkout lại khi đang ACTIVE bị từ chối (phải dùng đổi gói)', async () => {
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/billing/checkout`, { planCode: 'SCALE', billingInterval: 'MONTH', extraSeats: 0 }),
      CODES.BILLING_INVALID_PLAN_CHANGE, 'checkout lần hai');
  });
  await flow.step('Pool Agency: gom thêm 2 tổ chức (đủ 3), tổ chức thứ 4 bị từ chối', async () => {
    for (let i = 1; i <= 2; i++) {
      const p = await client.post('/api/v1/profiles', { name: `E2E Agency phụ ${i} ${ctx.runId}` });
      await client.post(`/api/v1/profiles/${profileId}/billing/pool/members`, { profileId: p.id });
      const shared = await client.get(`/api/v1/profiles/${p.id}/billing/entitlements`);
      assertEq(shared.planCode, 'AGENCY', `tổ chức phụ ${i} dùng chung gói`);
    }
    const extra = await client.post('/api/v1/profiles', { name: `E2E Agency phụ 3 ${ctx.runId}` });
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/billing/pool/members`, { profileId: extra.id }),
      CODES.BILLING_POOL_FULL, 'tổ chức thứ 4');
    const usage = await client.get(`/api/v1/profiles/${profileId}/billing/usage`);
    assertEq(usage.poolProfiles, 3, 'usage.poolProfiles');
  });

  const ws = await prepareWorkspace(flow, ctx, client, profileId, 'Agency');
  await exerciseFeatures(flow, ctx, client, profileId, ws, 'AGENCY');

  await flow.step('Huỷ gói: hiệu lực cuối kỳ, quyền còn nguyên tới hết kỳ đã trả', async () => {
    const s = await client.post(`/api/v1/profiles/${profileId}/billing/cancel`);
    assert(s.canceledAt, 'canceledAt chưa được ghi');
    const e = await client.get(`/api/v1/profiles/${profileId}/billing/entitlements`);
    assertEq(e.status, 'ACTIVE', 'entitlements.status sau huỷ');
    assertEq(e.planCode, 'AGENCY', 'entitlements.planCode sau huỷ');
    const events = await client.get(`/api/v1/profiles/${profileId}/billing/events`);
    assert(events.length >= 2, `lịch sử thuê bao quá ngắn: ${events.map((x) => x.type).join(',')}`);
  });
}
