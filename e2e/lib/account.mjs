// Các bước dùng chung của mọi luồng gói: đăng ký → xác thực email → đăng nhập → tạo tổ chức → mua gói.
import { ApiError, Client } from './http.mjs';
import { verifyLinkFor } from './mailbox.mjs';
import * as db from './db.mjs';
import * as paddle from './paddle.mjs';
import { assert, assertEq } from './report.mjs';

export const PASSWORD = 'E2e-Passw0rd!';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/**
 * Đăng nhập web. Mọi người dùng của e2e đi từ cùng một IP, mà /api/auth/login giới hạn 10 lần/phút/IP
 * (RateLimitService.LOGIN_LIMIT_PER_MINUTE) — gặp 429 thì chờ cửa sổ trôi rồi thử lại, như người thật bấm lại.
 */
export async function login(client, emailOrUsername, password = PASSWORD) {
  for (let attempt = 0; ; attempt++) {
    const r = await client.raw('POST', '/api/auth/login', { body: { emailOrUsername, password } });
    if (r.status === 429 && attempt < 8) {
      await sleep(10_000);
      continue;
    }
    if (r.status >= 400) throw new ApiError('POST', '/api/auth/login', r.status, r.body);
    return r.body;
  }
}

/** Đăng ký THẬT qua /api/auth/signup, lấy link xác thực từ "hộp thư" (log API), mở link, rồi đăng nhập web (cookie). */
export async function registerOwner(flow, ctx, plan) {
  const slug = `${plan.toLowerCase()}_${ctx.runId}`;
  const email = `owner.${slug}@e2e.test`;
  const client = new Client(ctx.baseUrl, `owner-${plan}`);

  await flow.must('Đăng ký tài khoản (POST /api/auth/signup)', async () => {
    await client.post('/api/auth/signup', { username: `owner_${slug}`, email, password: PASSWORD, displayName: `Owner ${plan}` });
  });
  await flow.step('Chưa xác thực email thì không đăng nhập được', async () => {
    const r = await client.raw('POST', '/api/auth/login', { body: { emailOrUsername: email, password: PASSWORD } });
    assert(r.status >= 400, `đăng nhập trước khi xác thực lại thành công (HTTP ${r.status})`);
  });
  await flow.must('Mở link xác thực email', async () => {
    const link = new URL(await verifyLinkFor(ctx.apiLog, email));
    await client.get(link.pathname + link.search);
  });
  await flow.must('Đăng nhập web (cookie access_token + refresh_token)', async () => {
    await login(client, email);
    assert(client.cookies.has('access_token'), 'không nhận được cookie access_token');
    const me = await client.get('/api/v1/users/me');
    assertEq(me.email, email, 'users/me.email');
    assertEq(me.emailVerified, true, 'users/me.emailVerified');
  });
  return { client, email };
}

async function loginSeeded(ctx, email, label) {
  const client = new Client(ctx.baseUrl, label);
  await login(client, email);
  const me = await client.get('/api/v1/users/me');
  return { client, userId: me.id, username: me.username, email: me.email };
}

/** Thành viên đã seed (e2e/seed/e2e-seed.sql: e2e.memberNN@e2e.test). */
export const loginSeededMember = (ctx, n) =>
  loginSeeded(ctx, `e2e.member${String(n).padStart(2, '0')}@e2e.test`, `member-${n}`);

/** Chủ tổ chức đã seed cho các luồng vòng đời (e2e.ownerNN@e2e.test) — mỗi luồng một người, không dùng chung. */
export const loginSeededOwner = (ctx, n) =>
  loginSeeded(ctx, `e2e.owner${String(n).padStart(2, '0')}@e2e.test`, `owner-${n}`);

/** Quản trị hệ thống (UserRole.ADMIN) đã seed. */
export const loginAdmin = (ctx) => loginSeeded(ctx, 'e2e.admin@e2e.test', 'admin');

export async function createOrganization(flow, client, name) {
  return flow.must(`Tạo tổ chức "${name}" (POST /api/v1/profiles)`, async () => {
    const p = await client.post('/api/v1/profiles', { name });
    assertEq(p.role, 'OWNER', 'vai trò người tạo');
    return p.id;
  });
}

export function entitlements(client, profileId) {
  return client.get(`/api/v1/profiles/${profileId}/billing/entitlements`);
}

/** Thuê bao chỉ kích hoạt khi webhook về (async) — chờ entitlements đổi trạng thái. */
export async function waitForEntitlements(client, profileId, predicate, timeoutMs = 10000) {
  const deadline = Date.now() + timeoutMs;
  let last;
  while (Date.now() < deadline) {
    last = await entitlements(client, profileId);
    if (predicate(last)) return last;
    await sleep(300);
  }
  throw new Error(`entitlements không đạt điều kiện sau ${timeoutMs} ms; lần cuối: ${JSON.stringify(last)}`);
}

/** Checkout ở cổng giả (chưa trả tiền): thuê bao PENDING hoặc giữ trạng thái cũ, trả {subscriptionId, checkoutUrl}. */
export async function checkout(flow, client, profileId, { planCode, interval, extraSeats = 0 }) {
  return flow.must(`Checkout gói ${planCode}/${interval}${extraSeats ? ` +${extraSeats} ghế` : ''}`, async () => {
    const co = await client.post(`/api/v1/profiles/${profileId}/billing/checkout`, { planCode, billingInterval: interval, extraSeats });
    assert(co.subscriptionId, 'checkout không trả subscriptionId');
    assert(String(co.checkoutUrl).startsWith('fake://checkout/'), `checkoutUrl lạ: ${co.checkoutUrl}`);
    return co;
  });
}

/**
 * Checkout → khách trả tiền (e2e đóng vai Paddle phát đúng chuỗi transaction.paid → subscription.created →
 * subscription.activated → transaction.completed) → chờ ACTIVE đúng gói → kiểm sổ tiền đúng số USD.
 * Trả { ent, paddle, subscriptionId }; `paddle` dùng tiếp cho gia hạn / thu hỏng / đổi gói / huỷ.
 */
export async function subscribe(flow, ctx, client, profileId, { planCode, interval, extraSeats = 0 }) {
  const co = await checkout(flow, client, profileId, { planCode, interval, extraSeats });
  const sub = new paddle.PaddleSubscription(ctx.baseUrl, { ourSubscriptionId: co.subscriptionId, planCode, interval, extraSeats });
  await flow.step('Trước khi Paddle báo về, thuê bao chưa có quyền (không tin trình duyệt quay về)', async () => {
    const e = await entitlements(client, profileId);
    assert(!(e.status === 'ACTIVE' && e.planCode === planCode && !e.trialing), `đã ACTIVE ${planCode} trước webhook: ${JSON.stringify(e)}`);
  });
  await flow.must('Paddle báo thanh toán xong: transaction.paid → subscription.created/activated → transaction.completed', () => sub.activate());
  const ent = await flow.must(`Gói ${planCode} ACTIVE trong entitlements`, () =>
    waitForEntitlements(client, profileId, (e) => e.status === 'ACTIVE' && e.planCode === planCode && !e.trialing));
  await flow.step(`Sổ tiền ghi giao dịch COMPLETED đúng $${paddle.amountUsd(planCode, interval, extraSeats)} USD`, async () => {
    const s = await client.get(`/api/v1/profiles/${profileId}/billing/subscription`);
    assertEq(s.status, 'ACTIVE', 'subscription.status');
    assertEq(s.billingInterval, interval, 'subscription.billingInterval');
    assertEq(s.purchasedSeats, extraSeats, 'subscription.purchasedSeats');
    const txns = db.transactionsOf(co.subscriptionId);
    assertEq(txns.length, 1, 'số giao dịch');
    assertEq(txns[0].status, 'COMPLETED', 'giao dịch.status');
    assertEq(txns[0].amount, paddle.amountUsd(planCode, interval, extraSeats), 'giao dịch.amount');
    assertEq(txns[0].currency, 'USD', 'giao dịch.currency');
  });
  await flow.step('Webhook gửi lại (trùng event_id) được ack, không ghi sổ lần hai', async () => {
    await sub.send(sub.lastEvent); // transaction.completed của lượt kích hoạt, Paddle retry
    await sub.send(sub.lastEvent);
    assertEq(db.transactionsOf(co.subscriptionId).length, 1, 'số giao dịch sau khi Paddle gửi lại');
  });
  return { ent, paddle: sub, subscriptionId: co.subscriptionId };
}
