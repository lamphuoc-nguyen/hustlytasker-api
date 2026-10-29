// HTTP client cho e2e: giữ cookie như trình duyệt (access_token, refresh, XSRF-TOKEN) và gắn X-XSRF-TOKEN
// vào MỌI request ghi. Token CSRF được cấp lại sau mỗi response (SecurityConfig .spa()), nên đọc lại từ jar
// ngay trước từng request — đừng cache.

export class ApiError extends Error {
  constructor(method, path, status, body) {
    const code = body && typeof body === 'object' ? body.code : undefined;
    const msg = body && typeof body === 'object' ? body.message : String(body ?? '');
    super(`${method} ${path} -> HTTP ${status}${code ? ` code=${code}` : ''}: ${msg}`);
    this.status = status;
    this.code = code;
    this.body = body;
  }
}

export class Client {
  constructor(baseUrl, label = 'anon') {
    this.baseUrl = baseUrl.replace(/\/$/, '');
    this.label = label;
    this.cookies = new Map();
  }

  #storeCookies(res) {
    const setCookies = typeof res.headers.getSetCookie === 'function' ? res.headers.getSetCookie() : [];
    for (const raw of setCookies) {
      const [pair, ...attrs] = raw.split(';');
      const eq = pair.indexOf('=');
      const name = pair.slice(0, eq).trim();
      const value = pair.slice(eq + 1).trim();
      const expired = attrs.some((a) => /^\s*max-age=0\s*$/i.test(a)) || value === '';
      if (expired) this.cookies.delete(name);
      else this.cookies.set(name, value);
    }
  }

  #cookieHeader() {
    return [...this.cookies].map(([k, v]) => `${k}=${v}`).join('; ');
  }

  async #ensureXsrf() {
    if (!this.cookies.has('XSRF-TOKEN')) {
      await this.raw('GET', '/actuator/health');
    }
  }

  async raw(method, path, { body, headers = {}, rawBody } = {}) {
    const h = { Accept: 'application/json', ...headers };
    if (this.cookies.size) h.Cookie = this.#cookieHeader();
    if (!['GET', 'HEAD'].includes(method) && this.cookies.has('XSRF-TOKEN')) {
      h['X-XSRF-TOKEN'] = decodeURIComponent(this.cookies.get('XSRF-TOKEN'));
    }
    let payload;
    if (rawBody !== undefined) {
      payload = rawBody;
    } else if (body !== undefined) {
      h['Content-Type'] = 'application/json';
      payload = JSON.stringify(body);
    }
    const res = await fetch(this.baseUrl + path, { method, headers: h, body: payload, redirect: 'manual' });
    this.#storeCookies(res);
    const text = await res.text();
    let parsed = text;
    try {
      parsed = text ? JSON.parse(text) : null;
    } catch {
      // body không phải JSON (file XLSX, HTML lỗi) — giữ chuỗi thô
    }
    return { status: res.status, body: parsed, headers: res.headers };
  }

  /** Gọi và trả `data` của ApiResponse; HTTP >= 400 ⇒ ném ApiError (mang status + code nghiệp vụ). */
  async call(method, path, body, headers) {
    if (!['GET', 'HEAD'].includes(method)) await this.#ensureXsrf();
    const res = await this.raw(method, path, { body, headers });
    if (res.status >= 400) throw new ApiError(method, path, res.status, res.body);
    return res.body && typeof res.body === 'object' && 'data' in res.body ? res.body.data : res.body;
  }

  get(path) { return this.call('GET', path); }
  post(path, body, headers) { return this.call('POST', path, body ?? {}, headers); }
  put(path, body, headers) { return this.call('PUT', path, body ?? {}, headers); }
  patch(path, body, headers) { return this.call('PATCH', path, body ?? {}, headers); }
  del(path) { return this.call('DELETE', path); }
}
