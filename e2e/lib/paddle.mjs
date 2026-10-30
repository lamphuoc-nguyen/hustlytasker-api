// Webhook Paddle cho FakePaymentGateway (app.billing.mock=true). Bản giả xác minh chữ ký THẬT với secret cố định
// FakePaymentGateway.WEBHOOK_SECRET, cùng định dạng Paddle: `ts=<giây>;h1=<hex HMAC-SHA256("<ts>:<body>")>`.
// Kích hoạt / gia hạn / thu hỏng / đổi gói / huỷ đều đến TỪ WEBHOOK (không phải từ trình duyệt quay về) — nên e2e
// đóng vai Paddle ở đúng các bước đó, với hình dạng payload và thứ tự sự kiện đã đo trên sandbox thật (H22, 2026-09-10):
// transaction.paid → subscription.created → subscription.activated → transaction.completed.
import { createHmac, randomUUID } from 'node:crypto';
import { webhookProcessed } from './db.mjs';
import { Client } from './http.mjs';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** Chờ WebhookEvent.processedAt của một event_id. Một lần gửi lại trùng id cũng qua đây (đã xử lý từ trước). */
export async function waitProcessed(eventId, timeoutMs = 8000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (webhookProcessed(eventId) === true) return;
    await sleep(150);
  }
  throw new Error(`webhook ${eventId} chưa được xử lý sau ${timeoutMs} ms (processedAt trống)`);
}

export const FAKE_WEBHOOK_SECRET = 'fake-webhook-secret';
export const WEBHOOK_PATH = '/api/v1/webhooks/paddle';

// Khớp e2e/seed/e2e-seed.sql — id giá giả gắn vào bảng Plan để webhook mang `items` như Paddle thật.
export const PRICE_IDS = {
  STUDIO: { MONTH: 'pri_e2e_studio_month', YEAR: 'pri_e2e_studio_year', SEAT_MONTH: 'pri_e2e_studio_seat_month', SEAT_YEAR: 'pri_e2e_studio_seat_year' },
  AGENCY: { MONTH: 'pri_e2e_agency_month', YEAR: 'pri_e2e_agency_year', SEAT_MONTH: 'pri_e2e_agency_seat_month', SEAT_YEAR: 'pri_e2e_agency_seat_year' },
  SCALE: { MONTH: 'pri_e2e_scale_month', YEAR: 'pri_e2e_scale_year', SEAT_MONTH: 'pri_e2e_scale_seat_month', SEAT_YEAR: 'pri_e2e_scale_seat_year' },
};

// Giá USD trong catalog Paddle (F17 H22-3): gói tháng · gói TRỌN năm · ghế tháng · ghế năm.
export const USD = {
  STUDIO: { MONTH: 35, YEAR: 348, SEAT_MONTH: 6, SEAT_YEAR: 72 },
  AGENCY: { MONTH: 119, YEAR: 1188, SEAT_MONTH: 5, SEAT_YEAR: 60 },
  SCALE: { MONTH: 299, YEAR: 2988, SEAT_MONTH: 4, SEAT_YEAR: 48 },
};

export function amountUsd(planCode, interval, extraSeats = 0) {
  const p = USD[planCode];
  return interval === 'YEAR' ? p.YEAR + extraSeats * p.SEAT_YEAR : p.MONTH + extraSeats * p.SEAT_MONTH;
}

export function sign(rawBody, secret = FAKE_WEBHOOK_SECRET, ts = Math.floor(Date.now() / 1000)) {
  const h1 = createHmac('sha256', secret).update(`${ts}:${rawBody}`).digest('hex');
  return `ts=${ts};h1=${h1}`;
}

function addInterval(start, interval) {
  const end = new Date(start);
  if (interval === 'YEAR') end.setUTCFullYear(end.getUTCFullYear() + 1);
  else end.setUTCMonth(end.getUTCMonth() + 1);
  return end;
}

function items(planCode, interval, extraSeats) {
  const ids = PRICE_IDS[planCode];
  const out = [{ price: { id: interval === 'YEAR' ? ids.YEAR : ids.MONTH }, quantity: 1 }];
  if (extraSeats > 0) out.push({ price: { id: interval === 'YEAR' ? ids.SEAT_YEAR : ids.SEAT_MONTH }, quantity: extraSeats });
  return out;
}

/** POST webhook đã ký; trả {status, body}. `signature` cho phép test chữ ký hỏng/hết hạn. */
export async function deliver(client, event, { signature, headers } = {}) {
  const raw = JSON.stringify(event);
  return client.raw('POST', WEBHOOK_PATH, {
    rawBody: raw,
    headers: { 'Content-Type': 'application/json', ...(signature === null ? {} : { 'Paddle-Signature': signature ?? sign(raw) }), ...headers },
  });
}

/**
 * Một thuê bao phía Paddle. Giữ id Paddle (sub_/ctm_), gói/chu kỳ/ghế hiện tại và kỳ thanh toán; mỗi hàm phát đúng
 * chuỗi sự kiện Paddle phát cho tình huống đó. `custom_data` cố ý KHÔNG đổi sau checkout — Paddle không cập nhật nó
 * khi đổi gói (H22), và chính chỗ đó từng ghi đè ngược gói.
 */
export class PaddleSubscription {
  constructor(baseUrl, { ourSubscriptionId, planCode, interval, extraSeats = 0 }) {
    this.client = new Client(baseUrl, 'paddle');
    this.ourSubscriptionId = ourSubscriptionId;
    this.checkoutPlan = planCode;
    this.planCode = planCode;
    this.interval = interval;
    this.extraSeats = extraSeats;
    this.id = `sub_e2e_${randomUUID().slice(0, 12)}`;
    this.customerId = `ctm_e2e_${randomUUID().slice(0, 12)}`;
    this.periodStart = new Date();
    this.periodEnd = addInterval(this.periodStart, interval);
    this.status = 'active';
    this.scheduledCancel = false;
    this.sent = [];
  }

  #customData() {
    return { subscriptionId: this.ourSubscriptionId, planCode: this.checkoutPlan };
  }

  subscriptionEvent(type, overrides = {}) {
    return {
      event_id: `evt_e2e_${randomUUID()}`,
      event_type: type,
      occurred_at: new Date().toISOString(),
      data: {
        id: this.id,
        status: this.status,
        customer_id: this.customerId,
        current_billing_period: { starts_at: this.periodStart.toISOString(), ends_at: this.periodEnd.toISOString() },
        canceled_at: this.status === 'canceled' ? new Date().toISOString() : null,
        scheduled_change: this.scheduledCancel ? { action: 'cancel', effective_at: this.periodEnd.toISOString() } : null,
        items: items(this.planCode, this.interval, this.extraSeats),
        custom_data: this.#customData(),
        ...overrides,
      },
    };
  }

  transactionEvent(type, { totalUsd } = {}) {
    const usd = totalUsd ?? amountUsd(this.planCode, this.interval, this.extraSeats);
    return {
      event_id: `evt_e2e_${randomUUID()}`,
      event_type: type,
      occurred_at: new Date().toISOString(),
      data: {
        id: `txn_e2e_${randomUUID().slice(0, 12)}`,
        status: type === 'transaction.completed' ? 'completed' : type === 'transaction.payment_failed' ? 'past_due' : 'paid',
        subscription_id: this.id,
        customer_id: this.customerId,
        currency_code: 'USD',
        details: { totals: { total: String(Math.round(usd * 100)) } },
        billing_period: { starts_at: this.periodStart.toISOString(), ends_at: this.periodEnd.toISOString() },
        items: items(this.planCode, this.interval, this.extraSeats),
        custom_data: this.#customData(),
      },
    };
  }

  /**
   * Gửi rồi CHỜ app xử lý xong (WebhookEvent.processedAt): controller trả 200 ngay, xử lý thật chạy async. Không chờ thì
   * kiểm tra ngay sau đó đọc trạng thái cũ. (Trước N72 sự kiện kế tiếp còn xử lý chồng ⇒ OptimisticLock ⇒ kẹt chờ sweep;
   * nay app khoá dòng thuê bao nên chúng xếp hàng — bước "bắn dồn" ở flows/webhook-security.mjs giữ vai hồi quy.)
   * `wait: false` để mô phỏng bắn dồn.
   */
  async send(event, { wait = true, ...opts } = {}) {
    const r = await deliver(this.client, event, opts);
    this.sent.push({ type: event.event_type, id: event.event_id, status: r.status });
    this.lastEvent = event;
    if (r.status !== 200) throw new Error(`webhook ${event.event_type} → HTTP ${r.status}: ${JSON.stringify(r.body)}`);
    if (wait) await waitProcessed(event.event_id);
    return event;
  }

  /** Khách trả tiền xong ở trang checkout. */
  async activate() {
    await this.send(this.transactionEvent('transaction.paid'));
    await this.send(this.subscriptionEvent('subscription.created'));
    await this.send(this.subscriptionEvent('subscription.activated'));
    return this.send(this.transactionEvent('transaction.completed'));
  }

  /** Paddle tự trừ tiền kỳ sau: kỳ mới + giao dịch hoàn tất. */
  async renew() {
    this.periodStart = this.periodEnd;
    this.periodEnd = addInterval(this.periodStart, this.interval);
    await this.send(this.subscriptionEvent('subscription.updated'));
    return this.send(this.transactionEvent('transaction.completed'));
  }

  /** Trừ tiền gia hạn hỏng: Paddle bắt đầu Smart Retries. */
  async paymentFailed() {
    this.status = 'past_due';
    await this.send(this.transactionEvent('transaction.payment_failed'));
    return this.send(this.subscriptionEvent('subscription.past_due'));
  }

  /** Một lượt retry thành công (hoặc khách đổi thẻ): kỳ mới bắt đầu. */
  async recover() {
    this.status = 'active';
    this.periodStart = new Date();
    this.periodEnd = addInterval(this.periodStart, this.interval);
    await this.send(this.transactionEvent('transaction.completed'));
    return this.send(this.subscriptionEvent('subscription.updated'));
  }

  /** Items đã đổi (sau change-plan của ta, hoặc khách tự đổi trong portal Paddle). */
  async changeItems({ planCode, interval = this.interval, extraSeats = 0, prorationUsd }) {
    this.planCode = planCode;
    this.interval = interval;
    this.extraSeats = extraSeats;
    await this.send(this.subscriptionEvent('subscription.updated'));
    if (prorationUsd !== undefined) await this.send(this.transactionEvent('transaction.completed', { totalUsd: prorationUsd }));
  }

  /** Khách bấm huỷ (ở app hoặc portal): Paddle ghi lịch huỷ cuối kỳ. */
  scheduleCancel() {
    this.scheduledCancel = true;
    return this.send(this.subscriptionEvent('subscription.updated'));
  }

  /**
   * Lịch huỷ bị gỡ (Resume của ta = PATCH `scheduled_change: null`, hoặc đổi gói gộp gỡ lịch huỷ — checklist C5/C7):
   * Paddle phát `subscription.updated` với `scheduled_change: null`. Hình dạng này CHƯA đo trên sandbox (checklist D1/D2).
   */
  unscheduleCancel() {
    this.scheduledCancel = false;
    return this.send(this.subscriptionEvent('subscription.updated'));
  }

  /** Tới mốc huỷ (hoặc hết lượt retry): thuê bao bị huỷ hẳn. */
  canceled() {
    this.status = 'canceled';
    this.scheduledCancel = false;
    return this.send(this.subscriptionEvent('subscription.canceled'));
  }
}

/** Sự kiện `subscription.activated` lẻ (giữ cho các test chữ ký/trùng lặp). */
export function subscriptionActivated(args) {
  return new PaddleSubscription('http://unused', args).subscriptionEvent('subscription.activated');
}
