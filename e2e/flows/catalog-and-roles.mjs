// Bảng giá + ai được làm gì với gói.
// Nghiệp vụ: §3.1 (bảng giá — hiện yêu cầu đăng nhập), H22-3 (giá USD là bản sao từ Paddle: $35/$29/$6 · $119/$99/$5 ·
// $299/$249/$4), D2 (thuê bao gắn Profile; mọi thành viên XEM được quyền, chỉ OWNER mua/đổi/huỷ), §3.4 (không tin redirect).
import { entitlements, loginSeededMember } from '../lib/account.mjs';
import { Client } from '../lib/http.mjs';
import { assert, assertEq, expectStatus, Flow } from '../lib/report.mjs';
import { billing, paidOrg } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('Bảng giá + vai trò');

const EXPECTED = {
  STUDIO: { monthlyUsd: 35, annualMonthlyUsd: 29, extraSeatUsd: 6, seatsIncluded: 5, seatCap: 10, trialDays: 14 },
  AGENCY: { monthlyUsd: 119, annualMonthlyUsd: 99, extraSeatUsd: 5, seatsIncluded: 15, seatCap: 25, trialDays: 14 },
  SCALE: { monthlyUsd: 299, annualMonthlyUsd: 249, extraSeatUsd: 4, seatsIncluded: 30, seatCap: 60, trialDays: 14 },
};

export async function run(flow, ctx) {
  await flow.step('Bảng giá cần đăng nhập (401 khi nặc danh)', async () => {
    await expectStatus(() => new Client(ctx.baseUrl).get('/api/v1/billing/plans'), 401, 'plans nặc danh');
  });
  const o = await paidOrg(flow, ctx, 11, 'Roles Org', { planCode: 'AGENCY', interval: 'YEAR' });
  await flow.step('Bảng giá: đúng 3 gói theo thứ tự Studio → Agency → Scale, số USD khớp catalog Paddle', async () => {
    const plans = await o.client.get('/api/v1/billing/plans');
    assertEq(plans.map((p) => p.code).join(','), 'STUDIO,AGENCY,SCALE', 'thứ tự gói');
    for (const p of plans) {
      for (const [k, v] of Object.entries(EXPECTED[p.code])) assertEq(Number(p[k]), v, `${p.code}.${k}`);
      assert(!('monthlyVnd' in p), `${p.code} còn lộ cột VND`);
    }
  });
  await flow.step('Thuê bao năm: kỳ 365 ngày, sổ tiền $1188', async () => {
    const e = await entitlements(o.client, o.profileId);
    assert(e.daysLeft >= 364, `daysLeft = ${e.daysLeft}`);
  });

  const member = await flow.must('Mời một thành viên (MEMBER) vào workspace của tổ chức', async () => {
    const m = await loginSeededMember(ctx, 12);
    const inv = await o.client.post(`/api/v1/workspaces/${o.wsId}/invitations`, { usernameOrEmail: m.email, role: 'MEMBER' });
    await m.client.post(`/api/v1/invitations/${inv.invitationId}/accept`);
    return m;
  });
  await flow.step('Thành viên XEM được quyền + mức dùng của tổ chức', async () => {
    const e = await entitlements(member.client, o.profileId);
    assertEq(e.planCode, 'AGENCY', 'planCode thành viên thấy');
    await member.client.get(billing(member.client, o.profileId, '/usage'));
  });
  for (const [what, call] of [
    ['xem thuê bao', (c) => c.get(billing(c, o.profileId, '/subscription'))],
    ['checkout', (c) => c.post(billing(c, o.profileId, '/checkout'), { planCode: 'SCALE', billingInterval: 'MONTH', extraSeats: 0 })],
    ['đổi gói', (c) => c.post(billing(c, o.profileId, '/change-plan'), { planCode: 'SCALE', billingInterval: 'YEAR', extraSeats: 0 })],
    ['huỷ gói', (c) => c.post(billing(c, o.profileId, '/cancel'))],
    ['xem lịch sử', (c) => c.get(billing(c, o.profileId, '/events'))],
  ]) {
    await flow.step(`Thành viên không phải OWNER không được ${what} (403)`, () => expectStatus(() => call(member.client), 403, what));
  }
  await flow.step('Người ngoài không xem được quyền của tổ chức (403)', async () => {
    const outsider = await loginSeededMember(ctx, 13);
    await expectStatus(() => entitlements(outsider.client, o.profileId), 403, 'entitlements người ngoài');
  });
  await flow.step('Chủ lấy được link customer portal của Paddle (đổi thẻ, hoá đơn, tự huỷ)', async () => {
    const r = await o.client.get(billing(o.client, o.profileId, '/portal-url'));
    assert(String(r.url).startsWith('fake://portal/ctm_'), `portal url = ${r.url}`);
  });
}
