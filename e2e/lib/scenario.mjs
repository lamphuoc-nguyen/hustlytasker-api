// Mảnh ghép dùng chung của các luồng vòng đời: một chủ seed + một tổ chức + (tuỳ chọn) gói đã trả tiền + một workspace,
// và ba phép thử "quyền hôm nay" — đọc được không, ghi được không, chức năng Agency+ có mở không.
import { createOrganization, entitlements, loginSeededOwner, subscribe } from './account.mjs';
import { ApiError } from './http.mjs';
import { CODES } from './features.mjs';
import { assertEq, expectRejected } from './report.mjs';

export async function ownerOrg(flow, ctx, ownerN, label) {
  const owner = await flow.must(`Chủ tổ chức seed e2e.owner${String(ownerN).padStart(2, '0')} đăng nhập`, () => loginSeededOwner(ctx, ownerN));
  const profileId = await createOrganization(flow, owner.client, `${label} ${ctx.runId}`);
  return { ...owner, profileId };
}

export async function paidOrg(flow, ctx, ownerN, label, plan) {
  const o = await ownerOrg(flow, ctx, ownerN, label);
  const sub = await subscribe(flow, ctx, o.client, o.profileId, plan);
  const wsId = await workspace(flow, o.client, o.profileId, label);
  return { ...o, ...sub, wsId };
}

export function workspace(flow, client, profileId, label) {
  return flow.must('Tạo workspace', async () => (await client.post(`/api/v1/profiles/${profileId}/workspaces`, { name: `${label} WS` })).id);
}

export const billing = (client, profileId, path = '') => `/api/v1/profiles/${profileId}/billing${path}`;

/** Đọc dữ liệu (danh sách task). */
export const readTasks = (client, wsId) => client.get(`/api/v1/workspaces/${wsId}/tasks`);
/** Một thao tác ghi đi qua assertWriteAllowed (tạo khách CRM). */
export const writeSomething = (client, wsId) => client.post(`/api/v1/workspaces/${wsId}/crm/clients`, { name: `Client ${Date.now()}` });
/** Một chức năng chỉ Agency/Scale có (ANALYTICS). */
export const agencyOnly = (client, wsId) => client.get(`/api/v1/workspaces/${wsId}/leaderboard`);

/** Khẳng định trạng thái quyền hiện tại của tổ chức, kèm thử thật đọc/ghi. */
export async function expectAccess(flow, client, profileId, wsId, state) {
  const label = { ACTIVE: 'ACTIVE: đọc + ghi được', GRACE: 'GRACE (chỉ-đọc): đọc được, ghi bị chặn 1270', LOCKED: 'LOCKED: đọc/ghi bị chặn 1271, trang gói vẫn mở' }[state];
  await flow.step(label, async () => {
    const e = await entitlements(client, profileId);
    assertEq(e.status, state, 'entitlements.status');
    if (state === 'ACTIVE') {
      await readTasks(client, wsId);
      await writeSomething(client, wsId);
    } else if (state === 'GRACE') {
      assertEq(e.readOnly, true, 'entitlements.readOnly');
      await readTasks(client, wsId);
      await expectRejected(() => writeSomething(client, wsId), CODES.BILLING_READ_ONLY, 'ghi khi GRACE');
    } else {
      await expectRejected(() => readTasks(client, wsId), CODES.BILLING_LOCKED, 'đọc khi LOCKED');
      await client.get(billing(client, profileId, '/subscription'));
      await client.get(billing(client, profileId, '/events'));
    }
  });
}

/** true nếu chức năng Agency+ đang mở; false nếu bị chặn 1272; lỗi khác thì ném. */
export async function agencyFeatureOpen(client, wsId) {
  try {
    await agencyOnly(client, wsId);
    return true;
  } catch (e) {
    if (e instanceof ApiError && e.code === CODES.BILLING_FEATURE_NOT_IN_PLAN) return false;
    throw e;
  }
}
