// STUDIO · mua thêm ghế tới trần và dùng hết.
// Nghiệp vụ: §3.2 + Q10 (ghế phụ bán theo GÓI: Studio $6/ghế/tháng; trần cứng seatCap 10), ghế đếm người OWNER/ADMIN/USER
// riêng biệt trên cả pool, chặn lúc CHẤP NHẬN lời mời (1273), D6 (vượt trần chỉ chặn thêm người, không đuổi ai).
import { loginSeededMember } from '../lib/account.mjs';
import { CODES } from '../lib/features.mjs';
import { assertEq, expectRejected, Flow } from '../lib/report.mjs';
import { billing, paidOrg } from '../lib/scenario.mjs';

export const createFlow = () => new Flow('STUDIO · mua thêm ghế tới trần');

export async function run(flow, ctx) {
  const o = await paidOrg(flow, ctx, 12, 'Seats Studio', { planCode: 'STUDIO', interval: 'MONTH', extraSeats: 5 });
  const { client, profileId, wsId, ent } = o;
  await flow.step('5 ghế gói + 5 ghế mua thêm = 10 (đúng trần), sổ tiền $65', () => assertEq(ent.seatLimit, 10, 'seatLimit'));

  const invite = async (n) => {
    const m = await loginSeededMember(ctx, n);
    const inv = await client.post(`/api/v1/workspaces/${wsId}/invitations`, { usernameOrEmail: m.email, role: 'MEMBER' });
    return () => m.client.post(`/api/v1/invitations/${inv.invitationId}/accept`);
  };
  await flow.step('9 thành viên chấp nhận lời mời ⇒ dùng đủ 10 ghế', async () => {
    for (let n = 14; n <= 20; n++) await (await invite(n))();
    for (const n of [1, 2]) await (await invite(n))();
    assertEq((await client.get(billing(client, profileId, '/usage'))).seatsUsed, 10, 'seatsUsed');
  });
  await flow.step('Người thứ 11 bị chặn lúc chấp nhận (1273)', async () => {
    const accept = await invite(3);
    await expectRejected(accept, CODES.BILLING_SEAT_CAP_EXCEEDED, 'ghế thứ 11');
  });
  await flow.step('Mua vượt trần cứng bị chặn ngay ở checkout/đổi gói (5 + 6 > 10)', async () => {
    await expectRejected(() => client.post(billing(client, profileId, '/change-plan'), { planCode: 'STUDIO', billingInterval: 'MONTH', extraSeats: 6 }),
      CODES.BILLING_SEAT_CAP_EXCEEDED, 'đổi gói +6 ghế');
  });
  await flow.step('Lên Agency giải toả: trần mới 15, người thứ 11 vào được', async () => {
    await client.post(billing(client, profileId, '/change-plan'), { planCode: 'AGENCY', billingInterval: 'MONTH', extraSeats: 0 });
    await (await invite(4))();
    assertEq((await client.get(billing(client, profileId, '/usage'))).seatsUsed, 11, 'seatsUsed');
  });
}
