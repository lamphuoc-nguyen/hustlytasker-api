// AGENCY · dùng chung gói cho nhiều tổ chức (pool 1/3/5).
// Nghiệp vụ: Q-A2-3 (gói Studio 1 · Agency 3 · Scale 5 tổ chức; chủ phải là OWNER của cả hai), AF A1.6 (slot pool không
// phải ghế — ghế đếm trên cả pool), luật "đang dùng chung thì không mua gói riêng / không vào pool khác".
import { entitlements } from '../lib/account.mjs';
import { CODES } from '../lib/features.mjs';
import { assertEq, expectRejected, expectStatus, Flow } from '../lib/report.mjs';
import { agencyFeatureOpen, billing, ownerOrg, paidOrg, readTasks, workspace } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('AGENCY · pool tổ chức');

export async function run(flow, ctx) {
  const o = await paidOrg(flow, ctx, 6, 'Pool Agency', { planCode: 'AGENCY', interval: 'MONTH' });
  const { client, profileId } = o;

  const branch = await flow.must('Tạo tổ chức chi nhánh + workspace', async () => {
    const p = await client.post('/api/v1/profiles', { name: `Pool Branch ${ctx.runId}` });
    return p.id;
  });
  await flow.step('Chi nhánh chưa vào pool ⇒ LOCKED, chưa tạo được workspace (1271)', async () => {
    assertEq((await entitlements(client, branch)).status, 'LOCKED', 'status chi nhánh');
    await expectRejected(() => client.post(`/api/v1/profiles/${branch}/workspaces`, { name: 'x' }), CODES.BILLING_LOCKED, 'tạo workspace khi LOCKED');
  });
  await flow.must('Gắn chi nhánh vào pool Agency', () => client.post(billing(client, profileId, '/pool/members'), { profileId: branch }));
  const branchWs = await workspace(flow, client, branch, 'Pool Branch');
  await flow.step('Chi nhánh dùng chung AGENCY: KPI mở, đọc ghi được', async () => {
    const e = await entitlements(client, branch);
    assertEq(e.planCode, 'AGENCY', 'planCode chi nhánh');
    assertEq(e.status, 'ACTIVE', 'status chi nhánh');
    assertEq(await agencyFeatureOpen(client, branchWs), true, 'ANALYTICS ở chi nhánh');
  });
  await flow.step('Chi nhánh đang dùng chung không tự mua gói riêng được (1269)', async () => {
    await expectRejected(() => client.post(billing(client, branch, '/checkout'), { planCode: 'STUDIO', billingInterval: 'MONTH', extraSeats: 0 }),
      CODES.BILLING_SUBSCRIPTION_ALREADY_EXISTS, 'checkout ở chi nhánh');
  });
  await flow.step('Tổ chức đã có gói riêng không gắn được vào pool (1278)', async () => {
    const own = await client.post('/api/v1/profiles', { name: `Pool Own Plan ${ctx.runId}` });
    await client.post(billing(client, own.id, '/trial'), { planCode: 'STUDIO', billingInterval: 'MONTH' }); // chủ này mua thẳng, chưa thử lần nào
    await expectRejected(() => client.post(billing(client, profileId, '/pool/members'), { profileId: own.id }),
      CODES.BILLING_PROFILE_ALREADY_IN_POOL, 'gắn tổ chức có gói riêng');
  });
  await flow.step('Người không phải OWNER của tổ chức đích không gắn được nó vào pool của mình', async () => {
    const stranger = await ownerOrg(flow, ctx, 7, 'Pool Stranger');
    await expectStatus(() => client.post(billing(client, profileId, '/pool/members'), { profileId: stranger.profileId }), 403, 'gắn tổ chức của người khác');
  });
  await flow.step('Chủ gói không tự gỡ tổ chức gốc khỏi pool (400)', async () => {
    await expectStatus(() => client.del(billing(client, profileId, `/pool/members/${profileId}`)), 400, 'gỡ tổ chức gốc');
  });
  await flow.step('Gỡ chi nhánh khỏi pool ⇒ chi nhánh LOCKED ngay, đọc bị chặn 1271', async () => {
    await client.del(billing(client, profileId, `/pool/members/${branch}`));
    assertEq((await entitlements(client, branch)).status, 'LOCKED', 'status chi nhánh sau khi gỡ');
    await expectRejected(() => readTasks(client, branchWs), CODES.BILLING_LOCKED, 'đọc ở chi nhánh bị gỡ');
  });
}
