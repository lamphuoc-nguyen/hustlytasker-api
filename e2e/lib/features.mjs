// Thao tác chức năng theo gói. Mỗi gate gọi đúng endpoint thật đi qua `requireFeature` / QuotaService; gói có tính năng
// ⇒ phải qua được gate, gói không có ⇒ phải bị chặn đúng mã 1272. Ma trận lấy từ V17 (bảng Plan), không chép tay
// từ bảng giá: chính mục đích của e2e là bắt chỗ code lệch khỏi gói đã bán.
import { randomUUID } from 'node:crypto';
import { loginSeededMember } from './account.mjs';
import { ApiError } from './http.mjs';
import { assert, assertEq, expectRejected } from './report.mjs';

export const CODES = {
  BILLING_READ_ONLY: 1270,
  BILLING_LOCKED: 1271,
  BILLING_FEATURE_NOT_IN_PLAN: 1272,
  BILLING_SEAT_CAP_EXCEEDED: 1273,
  BILLING_STORAGE_CAP_EXCEEDED: 1274,
  BILLING_INVOICE_QUOTA_EXCEEDED: 1275,
  BILLING_PORTAL_CLIENT_QUOTA_EXCEEDED: 1276,
  BILLING_POOL_FULL: 1277,
  BILLING_SUBSCRIPTION_ALREADY_EXISTS: 1269,
  BILLING_PROFILE_ALREADY_IN_POOL: 1278,
  BILLING_CODE_INVALID: 1279,
  BILLING_CODE_ALREADY_REDEEMED: 1280,
  BILLING_INVALID_PLAN_CHANGE: 1281,
  BILLING_TRIAL_ALREADY_USED: 1340,
  BILLING_NOTHING_TO_RESUME: 1635,
  BILLING_CANCEL_PENDING_USE_RESUME: 1636,
  REVIEW_SHARE_NOT_FOUND: 1308,
};

// Tính năng chỉ Agency/Scale có (V17). Studio phải ăn 1272 ở cả bốn.
const AGENCY_ONLY = ['PAYROLL_EXPORT', 'ANALYTICS', 'CLIENT_INTAKE', 'MCP'];

// Thành viên seed dành riêng cho từng luồng — không luồng nào đụng người của luồng khác.
const MEMBER_SLOTS = { STUDIO: [1, 2, 3, 4, 5], AGENCY: [6, 7, 8], SCALE: [9, 10, 11] };

const STORAGE_LIMIT = { STUDIO: 250e9, AGENCY: 1e12, SCALE: 3e12 };

/** Workspace + khách + dự án + task + hồ sơ nhận tiền: nền cho mọi thao tác phía sau. */
export async function prepareWorkspace(flow, ctx, client, profileId, label) {
  const ws = {};
  ws.id = await flow.must('Tạo workspace', async () =>
    (await client.post(`/api/v1/profiles/${profileId}/workspaces`, { name: `${label} Studio Floor`, description: 'e2e' })).id);
  ws.clientId = await flow.must('Tạo khách hàng CRM', async () =>
    (await client.post(`/api/v1/workspaces/${ws.id}/crm/clients`, { name: `${label} Client A` })).id);
  await flow.step('Tạo dự án (project-folder) cho khách', async () => {
    ws.projectId = (await client.post(`/api/v1/workspaces/${ws.id}/project-folders`, { clientId: ws.clientId, name: `${label} Launch Video` })).id;
  });
  await flow.step('Tạo task', async () => {
    const t = await client.post(`/api/v1/workspaces/${ws.id}/tasks`, { title: `${label} — dựng teaser 30s` });
    assert(t.id, 'task không có id');
    ws.taskId = t.id;
  });
  await flow.step('Tạo hồ sơ nhận tiền (billing profile) cho hoá đơn', async () => {
    ws.billingProfileId = (await client.post(`/api/v1/workspaces/${ws.id}/finance/billing-profiles`, {
      profileName: `${label} VCB`, beneficiaryName: `${label} Co`, bankName: 'Vietcombank', accountNumber: '0123456789',
      currency: 'đ', isDefault: true,
    })).id;
  });
  // BillingProfileRequest khai `currency = "$"`, `isDefault = false` bằng @Builder.Default — nhưng Jackson đi qua
  // @NoArgsConstructor nên hai default đó không được áp: bỏ trống ⇒ NULL ⇒ vi phạm NOT NULL "isDefault" ⇒ 400.
  await flow.step('Hồ sơ nhận tiền chỉ với 4 trường bắt buộc (isDefault/currency lấy mặc định)', async () => {
    await client.post(`/api/v1/workspaces/${ws.id}/finance/billing-profiles`, {
      profileName: `${label} ACB`, beneficiaryName: `${label} Co`, bankName: 'ACB', accountNumber: '9876543210',
    });
  });
  return ws;
}

/** Gọi `fn`; gói có tính năng ⇒ không được ăn 1272 (lỗi nghiệp vụ khác thì `allowCodes` liệt kê); không có ⇒ phải 1272. */
async function gate(flow, title, plan, feature, fn, { allowCodes = [] } = {}) {
  const inPlan = plan !== 'STUDIO' || !AGENCY_ONLY.includes(feature);
  await flow.step(`${inPlan ? 'Dùng được' : 'Bị chặn (1272)'}: ${title} [${feature}]`, async () => {
    if (!inPlan) {
      await expectRejected(fn, CODES.BILLING_FEATURE_NOT_IN_PLAN, title);
      return;
    }
    try {
      await fn();
    } catch (e) {
      if (e instanceof ApiError && allowCodes.includes(e.code)) return; // đã qua gate, vấp ở bước sau gate (id giả)
      throw e;
    }
  });
}

export async function exerciseFeatures(flow, ctx, client, profileId, ws, plan) {
  const W = `/api/v1/workspaces/${ws.id}`;

  // ---- tính năng mọi gói đều có ----
  await gate(flow, 'Tạo task hàng loạt (Velox batch)', plan, 'VELOX', async () => {
    await client.post(`${W}/tasks/batch`, { rows: [{ title: 'Batch 1' }, { title: 'Batch 2' }] });
  });
  await gate(flow, 'Gợi ý người nhận task', plan, 'VELOX', () => client.get(`${W}/assignee-suggestion`));
  await gate(flow, 'Báo giá theo bảng giá', plan, 'VELOX', () => client.post(`${W}/pricing-rules/quote`, {}));
  await gate(flow, 'Mở workspace lên chợ task', plan, 'MARKETPLACE_PUBLISH', () => client.patch(`${W}/marketplace`, { open: true }));
  await gate(flow, 'Link review có mật khẩu', plan, 'SHARE_LINK_PROTECTION',
    () => client.post('/api/v1/review/shares', { workspaceId: ws.id, assetIds: [randomUUID()], password: 'e2e-pass' }),
    { allowCodes: [CODES.REVIEW_SHARE_NOT_FOUND] });
  await gate(flow, 'Cổng khách hàng (share link CRM)', plan, 'CLIENT_PORTAL',
    () => client.post(`${W}/crm/clients/${ws.clientId}/share-links`, { role: 'APPROVER', expiresInDays: 30 }));
  await gate(flow, 'Cấu hình thưởng (bảng lương đầy đủ)', plan, 'PAYROLL_FULL',
    () => client.get(`/api/v1/profiles/${profileId}/bonus-config`));

  // ---- tính năng chỉ Agency+ ----
  await gate(flow, 'Xuất lương XLSX', plan, 'PAYROLL_EXPORT', async () => {
    const r = await client.raw('GET', `${W}/tasks/export/monthly.xlsx?periodId=all`);
    if (r.status >= 400) throw new ApiError('GET', 'monthly.xlsx', r.status, r.body);
    assert(String(r.headers.get('content-type')).includes('spreadsheet'), `content-type lạ: ${r.headers.get('content-type')}`);
  });
  await gate(flow, 'Bảng xếp hạng KPI', plan, 'ANALYTICS', () => client.get(`${W}/leaderboard`));
  await gate(flow, 'Phân tích KPI đội ngũ', plan, 'ANALYTICS', () => client.get(`${W}/analytics`));
  await gate(flow, 'Nhận yêu cầu khách tự gửi (intake)', plan, 'CLIENT_INTAKE', async () => {
    try {
      await client.post(`${W}/client-requests/${randomUUID()}/accept`);
    } catch (e) {
      // id giả: qua được gate thì vấp "không tìm thấy" — mọi mã KHÁC 1272 đều chứng minh gate đã cho qua
      if (e instanceof ApiError && e.code !== CODES.BILLING_FEATURE_NOT_IN_PLAN && e.status === 404) return;
      throw e;
    }
  });
  await gate(flow, 'Cấp token MCP cho Claude/GPT', plan, 'MCP',
    () => client.post(`/api/v1/profiles/${profileId}/mcp-tokens`, { name: `e2e ${plan}`, scope: 'READ', expiresInDays: 30 }));

  // ---- hạn mức ----
  await invoiceQuota(flow, client, W, ws, plan, profileId);
  await storageQuota(flow, client, ws, plan);
  await seats(flow, ctx, client, profileId, ws, plan);
  if (plan === 'STUDIO') await portalClientQuota(flow, client, W);
}

async function createInvoice(client, W, ws, n) {
  return client.post(`${W}/finance/invoices`, {
    clientId: ws.clientId, billingProfileId: ws.billingProfileId, requestedDepositDeduction: 0,
    items: [{ description: `Dựng video #${n}`, quantity: 1, unitPrice: 1500000 }],
  }, { 'Idempotency-Key': randomUUID() });
}

async function invoiceQuota(flow, client, W, ws, plan, profileId) {
  if (plan === 'STUDIO') {
    await flow.step('Hoá đơn: tạo đủ 5 trong tháng, hoá đơn thứ 6 bị chặn (1275)', async () => {
      for (let n = 1; n <= 5; n++) await createInvoice(client, W, ws, n);
      await expectRejected(() => createInvoice(client, W, ws, 6), CODES.BILLING_INVOICE_QUOTA_EXCEEDED, 'hoá đơn thứ 6');
    });
  } else {
    await flow.step('Hoá đơn: không giới hạn — tạo 6 hoá đơn trong tháng', async () => {
      for (let n = 1; n <= 6; n++) await createInvoice(client, W, ws, n);
      const usage = await client.get(`/api/v1/profiles/${profileId}/billing/usage`);
      assertEq(usage.invoicesThisMonth, 6, 'usage.invoicesThisMonth');
    });
  }
}

async function storageQuota(flow, client, ws, plan) {
  const initiate = (sizeBytes) => client.post('/api/v1/review/uploads/initiate',
    { workspaceId: ws.id, fileName: 'teaser.mp4', mimeType: 'video/mp4', sizeBytes }, { 'Idempotency-Key': randomUUID() });
  await flow.step('Upload video nhỏ (khởi tạo upload) được phép', async () => {
    const r = await initiate(50 * 1024 * 1024);
    assert(r, 'initiate không trả gì');
  });
  await flow.step(`Upload vượt dung lượng gói (${STORAGE_LIMIT[plan] / 1e9} GB) bị chặn (1274)`, async () => {
    await expectRejected(() => initiate(STORAGE_LIMIT[plan] + 1e9), CODES.BILLING_STORAGE_CAP_EXCEEDED, 'upload vượt dung lượng');
  });
}

/** Mời thành viên seed vào workspace, họ tự chấp nhận. Studio: chủ + 4 người = 5 ghế, người thứ 5 bị chặn lúc chấp nhận. */
async function seats(flow, ctx, client, profileId, ws, plan) {
  const slots = MEMBER_SLOTS[plan];
  const invite = async (n) => {
    const m = await loginSeededMember(ctx, n);
    const inv = await client.post(`/api/v1/workspaces/${ws.id}/invitations`, { usernameOrEmail: m.email, role: 'MEMBER', message: 'e2e' });
    assert(inv.invitationId, `lời mời cho ${m.email} không có invitationId: ${JSON.stringify(inv)}`);
    return { m, inv };
  };
  const accept = ({ m, inv }) => m.client.post(`/api/v1/invitations/${inv.invitationId}/accept`);

  const fit = plan === 'STUDIO' ? 4 : slots.length;
  await flow.step(`Mời ${fit} thành viên, họ chấp nhận và vào được workspace`, async () => {
    for (const n of slots.slice(0, fit)) {
      const pair = await invite(n);
      await accept(pair);
      const tasks = await pair.m.client.get(`/api/v1/workspaces/${ws.id}/tasks`);
      assert(tasks !== undefined, 'thành viên không đọc được danh sách task');
    }
    const usage = await client.get(`/api/v1/profiles/${profileId}/billing/usage`);
    assertEq(usage.seatsUsed, fit + 1, 'usage.seatsUsed (chủ + thành viên)');
  });
  if (plan === 'STUDIO') {
    await flow.step('Thành viên thứ 5 (ghế thứ 6) bị chặn lúc chấp nhận lời mời (1273)', async () => {
      const pair = await invite(slots[4]);
      await expectRejected(() => accept(pair), CODES.BILLING_SEAT_CAP_EXCEEDED, 'chấp nhận lời mời vượt ghế');
    });
  }
}

/** Studio: tối đa 10 khách có cổng. Khách thứ 11 tạo link cổng thì bị chặn. */
async function portalClientQuota(flow, client, W) {
  await flow.step('Cổng khách: 10 khách có link, khách thứ 11 bị chặn (1276)', async () => {
    // khách A đã có link từ bước CLIENT_PORTAL ⇒ thêm 9 khách nữa là đủ 10
    for (let i = 2; i <= 10; i++) {
      const c = await client.post(`${W}/crm/clients`, { name: `Portal Client ${i}` });
      await client.post(`${W}/crm/clients/${c.id}/share-links`, { role: 'VIEWER', expiresInDays: 30 });
    }
    const eleventh = await client.post(`${W}/crm/clients`, { name: 'Portal Client 11' });
    await expectRejected(() => client.post(`${W}/crm/clients/${eleventh.id}/share-links`, { role: 'VIEWER', expiresInDays: 30 }),
      CODES.BILLING_PORTAL_CLIENT_QUOTA_EXCEEDED, 'link cổng cho khách thứ 11');
  });
}
