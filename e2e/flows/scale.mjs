// Luồng SCALE: đăng ký → tổ chức → checkout NĂM kèm 30 ghế mua thêm (đúng trần 60) → webhook kích hoạt →
// thao tác đủ chức năng → gom 5 tổ chức vào pool.
import { createOrganization, registerOwner, subscribe } from '../lib/account.mjs';
import { CODES, exerciseFeatures, prepareWorkspace } from '../lib/features.mjs';
import { assert, assertEq, expectRejected, Flow } from '../lib/report.mjs';

export const createFlow = () => new Flow('SCALE');

export async function run(flow, ctx) {
  const { client } = await registerOwner(flow, ctx, 'SCALE');
  const profileId = await createOrganization(flow, client, `E2E Scale ${ctx.runId}`);

  await flow.step('Checkout Scale vượt trần ghế (30 + 31 > 60) bị từ chối', async () => {
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/billing/checkout`, { planCode: 'SCALE', billingInterval: 'YEAR', extraSeats: 31 }),
      CODES.BILLING_SEAT_CAP_EXCEEDED, 'checkout +31 ghế');
  });

  const { ent } = await subscribe(flow, ctx, client, profileId, { planCode: 'SCALE', interval: 'YEAR', extraSeats: 30 });
  await flow.step('Hạn mức Scale: 30 + 30 = 60 ghế · 3 TB · 4K · 5 tổ chức · giữ 365 ngày', async () => {
    assertEq(ent.seatLimit, 60, 'seatLimit');
    assertEq(ent.storageLimitBytes, 3_000_000_000_000, 'storageLimitBytes');
    assertEq(ent.profilesIncluded, 5, 'profilesIncluded');
    assert(ent.daysLeft >= 364, `trả năm mà daysLeft = ${ent.daysLeft}`);
    const plans = await client.get('/api/v1/billing/plans');
    const scale = plans.find((p) => p.code === 'SCALE');
    assertEq(scale.videoQuality, 'UHD_4K', 'Plan SCALE videoQuality');
    assertEq(scale.retentionDays, 365, 'Plan SCALE retentionDays');
  });
  await flow.step('Pool Scale: gom thêm 4 tổ chức (đủ 5), tổ chức thứ 6 bị từ chối', async () => {
    for (let i = 1; i <= 4; i++) {
      const p = await client.post('/api/v1/profiles', { name: `E2E Scale phụ ${i} ${ctx.runId}` });
      await client.post(`/api/v1/profiles/${profileId}/billing/pool/members`, { profileId: p.id });
    }
    const extra = await client.post('/api/v1/profiles', { name: `E2E Scale phụ 5 ${ctx.runId}` });
    await expectRejected(() => client.post(`/api/v1/profiles/${profileId}/billing/pool/members`, { profileId: extra.id }),
      CODES.BILLING_POOL_FULL, 'tổ chức thứ 6');
    const usage = await client.get(`/api/v1/profiles/${profileId}/billing/usage`);
    assertEq(usage.poolProfiles, 5, 'usage.poolProfiles');
  });

  const ws = await prepareWorkspace(flow, ctx, client, profileId, 'Scale');
  await exerciseFeatures(flow, ctx, client, profileId, ws, 'SCALE');
}
