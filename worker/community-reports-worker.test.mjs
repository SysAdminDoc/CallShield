import assert from "node:assert/strict";
import test, { mock } from "node:test";
import { createHash, createHmac, randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath } from "node:url";
import worker, {
  normalizePhoneNumberForReport,
  stripNationalTrunkPrefix,
  isPlausibleReportNumber,
  normalizeSmsDomain,
  sanitizeSmsDomains,
  sanitizeSmsReportFields,
  sanitizeSmsUrlIndicators,
  checkRateLimit,
  clientKey,
  limiterGroupKey,
  ReportGlobalCounter,
  ReportMarkers,
  DAILY_COUNT_KINDS,
  dailyCounts,
  markerOps,
  takeWorkerBudget,
  getClientIp,
  checkDedup,
  dedupTtl,
  duplicateRetryAfter,
  heldNumbersFrom,
  deriveReporterBucket,
  deriveReporterDevice,
  recordDedup,
  validateReportEnvironment,
  validatedReportId,
  githubRetryAfter,
} from "./community-reports-worker.js";

// Reports are sealed under a public key from REPORT_SEAL_PUBLIC_KEY. The tests
// make their own pair, so they can open what the Worker stored.
const { subtle } = globalThis.crypto;
const SEAL_KEYS = await subtle.generateKey(
  { name: "RSA-OAEP", modulusLength: 3072, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
  true,
  ["encrypt", "decrypt"],
);
const SEAL_PUBLIC_KEY = Buffer.from(await subtle.exportKey("spki", SEAL_KEYS.publicKey)).toString("base64");
const SEAL_KEY_ID = createHash("sha256").update(Buffer.from(SEAL_PUBLIC_KEY, "base64")).digest("hex").slice(0, 16);

/** Opens a stored report file (the base64 `content` of a GitHub PUT): its envelope, the report and the report's exact text. */
async function openSealed(content) {
  const envelope = JSON.parse(atob(content));
  assert.equal(envelope.sealed, 1, "the stored file is a sealed envelope");
  const raw = await subtle.decrypt({ name: "RSA-OAEP" }, SEAL_KEYS.privateKey, Buffer.from(envelope.wrapped_key, "base64"));
  const aes = await subtle.importKey("raw", raw, "AES-GCM", false, ["decrypt"]);
  const plain = await subtle.decrypt({ name: "AES-GCM", iv: Buffer.from(envelope.iv, "base64") }, aes, Buffer.from(envelope.data, "base64"));
  const text = new TextDecoder().decode(plain);
  return { envelope, report: JSON.parse(text), text };
}

const FIXTURES = JSON.parse(
  readFileSync(fileURLToPath(new URL("../scripts/normalizer_fixtures.json", import.meta.url)), "utf8"),
);

test("agrees with the Kotlin and Python normalizers on the shared fixture table", () => {
  // scripts/normalizer_fixtures.json is the single truth table for all three
  // implementations. If this fails, the worker has drifted from the app and/or
  // the merge pipeline and reports will land on a different database key.
  for (const { input, why, expected } of FIXTURES.cases) {
    assert.equal(normalizePhoneNumberForReport(input), expected.worker, `${JSON.stringify(input)}: ${why}`);
  }
});

test("strips national trunk prefixes typed into international numbers", () => {
  // Issue #6: "+86 0558 646 8536" was stored as +8605586468536, which
  // formatNumberToE164 never produces, so the row could never match a call.
  assert.equal(stripNationalTrunkPrefix("8605586468536"), "865586468536"); // China
  assert.equal(stripNationalTrunkPrefix("4402071234567"), "442071234567"); // UK
  assert.equal(stripNationalTrunkPrefix("49030123456"), "4930123456"); // Germany
  assert.equal(stripNationalTrunkPrefix("390612345678"), "390612345678"); // Italy keeps its 0
  assert.equal(stripNationalTrunkPrefix("2250707123456"), "2250707123456"); // Cote d'Ivoire keeps its 0
  assert.equal(stripNationalTrunkPrefix("865586468536"), "865586468536"); // already E.164
  assert.equal(stripNationalTrunkPrefix("12122345678"), "12122345678"); // NANP untouched
});

test("normalizes ASCII phone numbers for reports", () => {
  assert.equal(normalizePhoneNumberForReport("+1 (212) 555-1234"), "+12125551234");
  assert.equal(normalizePhoneNumberForReport("212-555-1234"), "+12125551234");
  assert.equal(normalizePhoneNumberForReport("+442071234567"), "+442071234567");
});

test("never NANP-ifies an explicitly international number totalling 10 digits", () => {
  // +45 Denmark and +47 Norway are 8-digit national numbers: cc + national =
  // exactly 10 digits. The bare-10-digit -> "+1" heuristic must not apply,
  // or the worker fabricates a valid-looking US number owned by a stranger.
  assert.equal(normalizePhoneNumberForReport("+4536963010"), "+4536963010");
  assert.equal(normalizePhoneNumberForReport("+47 21 93 01 00"), "+4721930100");
  assert.equal(normalizePhoneNumberForReport("‎" + "+45 36 96 30 10"), "+4536963010");
  // Bare 10-digit input (no "+") is still assumed NANP-local.
  assert.equal(normalizePhoneNumberForReport("2125551234"), "+12125551234");
});

test("strips formatting control marks before report normalization", () => {
  assert.equal(normalizePhoneNumberForReport("\u200E+\u200F1 212\u200B-555\u200E-1234"), "+12125551234");
});

test("rejects Unicode digit spoofing and overlong report numbers", () => {
  assert.equal(normalizePhoneNumberForReport("\u0661\u0662\u0663\u0664\u0665\u0666\u0667\u0668\u0669\u0660"), null);
  assert.equal(normalizePhoneNumberForReport("\uFF11\uFF12\uFF13\uFF14\uFF15\uFF16\uFF17\uFF18\uFF19\uFF10"), null);
  assert.equal(normalizePhoneNumberForReport("+1234567890123456"), null);
});

test("plausibility gate rejects fictional and malformed report numbers", () => {
  assert.equal(isPlausibleReportNumber("+12122345678"), true); // valid NANP
  assert.equal(isPlausibleReportNumber("+442071234567"), true); // valid UK
  assert.equal(isPlausibleReportNumber("+15551234567"), false); // NANP area code 555
  assert.equal(isPlausibleReportNumber("+12125550101"), false); // 555 exchange (fiction)
  assert.equal(isPlausibleReportNumber("+12119345678"), false); // N11 area code (211)
  assert.equal(isPlausibleReportNumber("+01145884697"), false); // leading-zero country code
  assert.equal(isPlausibleReportNumber("+1234567"), false); // too short
});

test("sanitizes SMS domain indicators without URL paths", () => {
  assert.equal(normalizeSmsDomain("HTTPS://Bad.Example/path?token=secret"), "bad.example");
  assert.equal(normalizeSmsDomain("bad.example/path/to/account"), "bad.example");
  assert.equal(normalizeSmsDomain("-bad.example"), null);
  assert.equal(normalizeSmsDomain("bad..example"), null);
});

test("deduplicates and limits SMS domain indicators", () => {
  const domains = sanitizeSmsDomains([
    "Bad.Example",
    "bad.example",
    "ok.example",
    "invalid",
    "x".repeat(254) + ".example",
  ]);
  assert.deepEqual(domains, ["bad.example", "ok.example"]);
});

test("sanitizes SMS URL indicator labels", () => {
  assert.deepEqual(
    sanitizeSmsUrlIndicators(["URL_PRESENT", "shortener", "shortener", "bad-path/secret", "x"]),
    ["url_present", "shortener"],
  );
});

test("drops raw SMS body fields from sanitized report fields", () => {
  const fields = sanitizeSmsReportFields({
    sms_body: "Your package is held. Visit https://bad.example/private",
    body: "raw message body",
    sms_domains: ["bad.example"],
    sms_url_indicators: ["url_present"],
  });
  assert.deepEqual(fields, {
    sms_domains: ["bad.example"],
    sms_url_indicators: ["url_present"],
  });
  assert.equal("sms_body" in fields, false);
  assert.equal("body" in fields, false);
});

// ── Rate-limit / dedup tests ──────────────────────────────────────────

/** In-memory KV stub for testing. */
function createMockKV() {
  const store = new Map();
  return {
    async get(key) {
      const entry = store.get(key);
      if (!entry) return null;
      if (entry.expiresAt && Date.now() >= entry.expiresAt) {
        store.delete(key);
        return null;
      }
      return entry.value;
    },
    async put(key, value, opts) {
      const expiresAt = opts?.expirationTtl
        ? Date.now() + opts.expirationTtl * 1000
        : undefined;
      store.set(key, { value, expiresAt });
    },
    _store: store,
  };
}

test("rate limiter allows requests within burst window", async () => {
  const kv = createMockKV();
  const env = { RATE_LIMIT: kv };

  for (let i = 0; i < 5; i++) {
    const rl = await checkRateLimit("1.2.3.4", env);
    assert.equal(rl.allowed, true, `request ${i + 1} should be allowed`);
  }
  // 6th request should be blocked
  const rl = await checkRateLimit("1.2.3.4", env);
  assert.equal(rl.allowed, false);
  assert.ok(rl.retryAfter > 0);
});

test("rate limiter isolates different IPs", async () => {
  const kv = createMockKV();
  const env = { RATE_LIMIT: kv };

  for (let i = 0; i < 5; i++) {
    await checkRateLimit("10.0.0.1", env);
  }
  // 10.0.0.1 is exhausted
  const blocked = await checkRateLimit("10.0.0.1", env);
  assert.equal(blocked.allowed, false);

  // 10.0.0.2 should still have its full quota
  const allowed = await checkRateLimit("10.0.0.2", env);
  assert.equal(allowed.allowed, true);
  assert.equal(kv._store.has("rl:unknown"), false);
});

test("missing client identity is rejected instead of entering a shared bucket", async () => {
  const kv = createMockKV();
  assert.equal(getClientIp(new Request("https://reports.example")), null);

  const rl = await checkRateLimit("", { RATE_LIMIT: kv });
  assert.equal(rl.allowed, false);
  assert.equal(rl.identityError, true);
  assert.equal(kv._store.size, 0);
});

test("corrupt rate-limit state is logged, reset, and surfaced as a state failure", async () => {
  const kv = createMockKV();
  kv._store.set("rl:203.0.113.40", { value: "{not-json" });
  const errors = [];
  const originalError = console.error;
  console.error = (...args) => errors.push(args.join(" "));
  try {
    const rl = await checkRateLimit("203.0.113.40", { RATE_LIMIT: kv });
    assert.equal(rl.allowed, false);
    assert.equal(rl.stateError, true);
  } finally {
    console.error = originalError;
  }
  assert.equal(errors.length > 0, true);
  assert.equal(JSON.parse(kv._store.get("rl:203.0.113.40").value).count, 1);
});

test("atomic limiter binding is authoritative over the KV counter", async () => {
  const kv = createMockKV();
  const calls = [];
  const env = {
    RATE_LIMIT: kv,
    REPORT_LIMITER: {
      async limit({ key }) {
        calls.push(key);
        return { success: calls.length <= 5 };
      },
    },
  };

  for (let i = 0; i < 5; i++) {
    const rl = await checkRateLimit("1.2.3.4", env);
    assert.equal(rl.allowed, true, `request ${i + 1} should be allowed`);
  }
  const blocked = await checkRateLimit("1.2.3.4", env);
  assert.equal(blocked.allowed, false);
  assert.ok(blocked.retryAfter > 0);
  assert.deepEqual(calls, Array(6).fill("1.2.3.4"));
  // The non-atomic KV counter must not be consulted while the limiter is bound.
  assert.equal(kv._store.has("rl:1.2.3.4"), false);
});

test("atomic limiter failure fails closed as a state error", async () => {
  const errors = [];
  const originalError = console.error;
  console.error = (...args) => errors.push(args.join(" "));
  try {
    const rl = await checkRateLimit("1.2.3.4", {
      RATE_LIMIT: createMockKV(),
      REPORT_LIMITER: {
        async limit() {
          throw new Error("limiter unavailable");
        },
      },
    });
    assert.equal(rl.allowed, false);
    assert.equal(rl.stateError, true);
  } finally {
    console.error = originalError;
  }
  assert.equal(errors.length > 0, true);
});

test("POST returns 429 when the atomic limiter refuses the request", async () => {
  const response = await worker.fetch(
    new Request("https://reports.example", {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "cf-connecting-ip": "203.0.113.50",
      },
      body: JSON.stringify({ number: "+12122340101", type: "spam" }),
    }),
    {
      RATE_LIMIT: createMockKV(),
      REPORT_LIMITER: { async limit() { return { success: false }; } },
      GITHUB_TOKEN: "test-token",
      REPORTER_BUCKET_SECRET: "s".repeat(32),
      REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
    },
  );
  assert.equal(response.status, 429);
  assert.ok(Number(response.headers.get("retry-after")) > 0);
});

test("one IPv6 /48 has a budget of its own across its /64s", async () => {
  const env = { RATE_LIMIT: createMockKV() };
  for (let i = 1; i <= 20; i++) {
    const rl = await checkRateLimit(`2001:db8:7:${i.toString(16)}::1`, env);
    assert.equal(rl.allowed, true, `/64 number ${i}`);
  }
  const refused = await checkRateLimit("2001:db8:7:ff::1", env);
  assert.equal(refused.allowed, false);
  assert.ok(refused.retryAfter > 0);
  // Another /48 has its own budget.
  assert.equal((await checkRateLimit("2001:db8:8:1::1", env)).allowed, true);
});

test("the Worker has one per-minute budget across every network", async () => {
  const env = { RATE_LIMIT: createMockKV() };
  // One client per /24, so no group budget refuses first.
  for (let i = 1; i <= 10; i++) {
    assert.equal((await checkRateLimit(`198.51.${i}.1`, env)).allowed, true, `client ${i}`);
    assert.equal((await takeWorkerBudget(env)).allowed, true, `report ${i}`);
  }
  assert.equal((await checkRateLimit("203.0.113.200", env)).allowed, true);
  const refused = await takeWorkerBudget(env);
  assert.equal(refused.allowed, false);
  assert.ok(refused.retryAfter > 0);
});

test("IPv4 clients share a group budget by /24", async () => {
  assert.equal(limiterGroupKey("192.0.2.77"), "192.0.2.0/24");
  assert.equal(limiterGroupKey("::ffff:192.0.2.77"), "192.0.2.0/24");
  assert.equal(limiterGroupKey("2001:db8:7:1::1"), clientKey("2001:db8:7:1::1", 48));

  const env = { RATE_LIMIT: createMockKV() };
  for (let i = 1; i <= 20; i++) {
    assert.equal((await checkRateLimit(`192.0.2.${i}`, env)).allowed, true, `address ${i}`);
  }
  const refused = await checkRateLimit("192.0.2.200", env);
  assert.equal(refused.allowed, false);
  assert.ok(refused.retryAfter > 0);
  assert.equal((await checkRateLimit("192.0.3.1", env)).allowed, true);
});

/** A Durable Object namespace that hands every location the same counter. */
function counterNamespace(counter = new ReportGlobalCounter()) {
  const names = [];
  return {
    names,
    counter,
    idFromName(name) {
      names.push(name);
      return { name };
    },
    get() {
      return { fetch: (url, init) => counter.fetch(new Request(url, init)) };
    },
  };
}

test("the Worker-wide counter takes 10 a minute, and a peek takes nothing", async () => {
  let now = 1_000_000;
  const counter = new ReportGlobalCounter(null, null, () => now);
  const ask = async (action) => (await counter.fetch(new Request(`https://global-counter/${action}`))).json();
  for (let i = 1; i <= 10; i++) {
    assert.equal((await ask("peek")).allowed, true, `peek ${i}`);
    assert.equal((await ask("take")).allowed, true, `take ${i}`);
  }
  const full = await ask("take");
  assert.equal(full.allowed, false);
  assert.equal(full.retryAfter, 60);
  assert.equal((await ask("peek")).allowed, false);
  now += 59_500;
  assert.equal((await ask("take")).retryAfter, 1);
  now += 500;
  assert.equal((await ask("take")).allowed, true);
  assert.equal((await counter.fetch(new Request("https://global-counter/reset"))).status, 404);
});

test("every location asks the one Worker-wide counter", async () => {
  const namespace = counterNamespace();
  const env = { RATE_LIMIT: createMockKV(), REPORT_GLOBAL_COUNTER: namespace };
  for (let i = 1; i <= 10; i++) {
    assert.equal((await checkRateLimit(`198.51.${i}.1`, env)).allowed, true, `client ${i}`);
    assert.equal((await takeWorkerBudget(env)).allowed, true, `report ${i}`);
  }
  assert.equal((await checkRateLimit("203.0.113.200", env)).allowed, false);
  assert.deepEqual(new Set(namespace.names), new Set(["all"]));
  // The KV fallback for the Worker-wide budget isn't used while the counter is bound.
  assert.equal(env.RATE_LIMIT._store.has("rlall"), false);
});

test("a full Worker-wide budget refuses a report before its markers are read", async () => {
  const namespace = counterNamespace();
  for (let i = 0; i < 10; i++) await namespace.counter.fetch(new Request("https://global-counter/take"));
  const markers = markerNamespace();
  const limiter = { async limit() { return { success: true }; } };
  const response = await worker.fetch(
    new Request("https://reports.example", {
      method: "POST",
      headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.60" },
      body: JSON.stringify({ number: "+12122340101", type: "spam" }),
    }),
    {
      RATE_LIMIT: createMockKV(),
      REPORT_LIMITER: limiter,
      REPORT_GROUP_LIMITER: limiter,
      REPORT_GLOBAL_COUNTER: namespace,
      REPORT_MARKERS: markers.namespace,
      GITHUB_TOKEN: "test-token",
      REPORTER_BUCKET_SECRET: "s".repeat(32),
      REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
    },
  );
  assert.equal(response.status, 429);
  assert.ok(Number(response.headers.get("retry-after")) > 0);
  assert.equal(namespace.names.length, 1);
  assert.equal(markers.cost.calls, 0);
});

test("a report the client's own limit refuses doesn't reach the Worker-wide counter", async () => {
  const namespace = counterNamespace();
  const env = {
    RATE_LIMIT: createMockKV(),
    REPORT_LIMITER: { async limit() { return { success: false }; } },
    REPORT_GLOBAL_COUNTER: namespace,
  };
  for (let i = 0; i < 50; i++) {
    assert.equal((await checkRateLimit("203.0.113.70", env)).allowed, false);
  }
  assert.deepEqual(namespace.names, []);
});

test("an unreachable Worker-wide counter fails closed as a state error", async () => {
  const errors = [];
  const originalError = console.error;
  console.error = (...args) => errors.push(args.join(" "));
  try {
    const rl = await checkRateLimit("203.0.113.80", {
      RATE_LIMIT: createMockKV(),
      REPORT_GLOBAL_COUNTER: {
        idFromName: (name) => ({ name }),
        get: () => ({ fetch: async () => { throw new Error("object unavailable"); } }),
      },
    });
    assert.equal(rl.allowed, false);
    assert.equal(rl.stateError, true);
  } finally {
    console.error = originalError;
  }
  assert.equal(errors.length > 0, true);
});

test("POST returns 429 when the /48 or the Worker-wide limiter refuses", async () => {
  for (const refusing of ["REPORT_GROUP_LIMITER", "REPORT_GLOBAL_LIMITER"]) {
    const keys = { REPORT_LIMITER: [], REPORT_GROUP_LIMITER: [], REPORT_GLOBAL_LIMITER: [] };
    const limiter = (name) => ({
      async limit({ key }) {
        keys[name].push(key);
        return { success: name !== refusing };
      },
    });
    const response = await worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "2001:db8:7:1::1" },
        body: JSON.stringify({ number: "+12122340101", type: "spam" }),
      }),
      {
        RATE_LIMIT: createMockKV(),
        REPORT_LIMITER: limiter("REPORT_LIMITER"),
        REPORT_GROUP_LIMITER: limiter("REPORT_GROUP_LIMITER"),
        REPORT_GLOBAL_LIMITER: limiter("REPORT_GLOBAL_LIMITER"),
        GITHUB_TOKEN: "test-token",
        REPORTER_BUCKET_SECRET: "s".repeat(32),
        REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
      },
    );
    assert.equal(response.status, 429, refusing);
    assert.ok(Number(response.headers.get("retry-after")) > 0, refusing);
    assert.deepEqual(keys.REPORT_LIMITER, [clientKey("2001:db8:7:1::1", 64)]);
    assert.deepEqual(keys.REPORT_GROUP_LIMITER, [clientKey("2001:db8:7:1::1", 48)]);
  }
});

test("a report refused as malformed, invalid or a duplicate doesn't spend the Worker-wide budget", async () => {
  // Each way the Worker-wide budget can be held: the counter object, the
  // rate-limiting binding, and the KV fallback.
  for (const holder of ["counter", "limiter", "kv"]) {
    const namespace = counterNamespace();
    const globalKeys = [];
    const env = { RATE_LIMIT: createMockKV(), GITHUB_TOKEN: "test-token", REPORTER_BUCKET_SECRET: "s".repeat(32), REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY };
    if (holder === "counter") env.REPORT_GLOBAL_COUNTER = namespace;
    if (holder === "limiter") {
      env.REPORT_GLOBAL_LIMITER = { async limit({ key }) { globalKeys.push(key); return { success: true }; } };
    }
    await recordDedup("203.0.113.90", "+12122340101", "spam", env);
    const refused = [
      ["{not json", 400],
      [JSON.stringify({ number: "+12125550142", type: "spam" }), 400],
      [JSON.stringify({ number: "+12122340101", type: "spam" }), 429],
    ];
    for (const [body, status] of refused) {
      const response = await worker.fetch(
        new Request("https://reports.example", {
          method: "POST",
          headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.90" },
          body,
        }),
        env,
      );
      assert.equal(response.status, status, `${holder}: ${body}`);
    }
    const peek = await (await namespace.counter.fetch(new Request("https://global-counter/peek"))).json();
    assert.equal(peek.remaining, 10, holder);
    assert.deepEqual(globalKeys, [], holder);
    assert.equal(env.RATE_LIMIT._store.has("rlall"), false, holder);
  }
});

test("only a report that's going to be stored spends the Worker-wide budget", async () => {
  const namespace = counterNamespace();
  const originalFetch = globalThis.fetch;
  let commits = 0;
  globalThis.fetch = async () => {
    commits += 1;
    return new Response("{}", { status: 201 });
  };
  const env = {
    RATE_LIMIT: createMockKV(),
    REPORT_GLOBAL_COUNTER: namespace,
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
  };
  const post = (ip) =>
    worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": ip },
        body: JSON.stringify({ number: "+12122340101", type: "spam" }),
      }),
      env,
    );
  try {
    // One client per /24, so no group budget refuses first.
    for (let i = 1; i <= 10; i++) {
      assert.equal((await post(`198.51.${i}.1`)).status, 200, `report ${i}`);
    }
    const refused = await post("203.0.113.200");
    assert.equal(refused.status, 429);
    assert.ok(Number(refused.headers.get("retry-after")) > 0);
    assert.equal(commits, 10);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("a Worker-wide budget that fills after the peek still refuses before the store", async () => {
  // Another location can take the last slot between this report's peek and its take.
  const counter = new ReportGlobalCounter();
  const namespace = counterNamespace(counter);
  const fetchCounter = counter.fetch.bind(counter);
  counter.fetch = async (request) => {
    if (new URL(request.url).pathname === "/peek") {
      for (let i = 0; i < 30; i++) await fetchCounter(new Request("https://global-counter/take"));
    }
    return fetchCounter(request);
  };
  const originalFetch = globalThis.fetch;
  let commits = 0;
  globalThis.fetch = async () => {
    commits += 1;
    return new Response("{}", { status: 201 });
  };
  try {
    const response = await worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.95" },
        body: JSON.stringify({ number: "+12122340101", type: "spam" }),
      }),
      {
        RATE_LIMIT: createMockKV(),
        REPORT_GLOBAL_COUNTER: namespace,
        GITHUB_TOKEN: "test-token",
        REPORTER_BUCKET_SECRET: "s".repeat(32),
        REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
      },
    );
    assert.equal(response.status, 429);
    assert.ok(Number(response.headers.get("retry-after")) > 0);
    assert.equal(commits, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("a Worker-wide counter that fails at the charge answers 503, and nothing is stored", async () => {
  const counter = new ReportGlobalCounter();
  const namespace = counterNamespace(counter);
  const fetchCounter = counter.fetch.bind(counter);
  counter.fetch = async (request) => {
    if (new URL(request.url).pathname === "/take") throw new Error("object unavailable");
    return fetchCounter(request);
  };
  const originalFetch = globalThis.fetch;
  const originalError = console.error;
  let commits = 0;
  globalThis.fetch = async () => {
    commits += 1;
    return new Response("{}", { status: 201 });
  };
  console.error = () => {};
  try {
    const response = await worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.96" },
        body: JSON.stringify({ number: "+12122340101", type: "spam" }),
      }),
      {
        RATE_LIMIT: createMockKV(),
        REPORT_GLOBAL_COUNTER: namespace,
        GITHUB_TOKEN: "test-token",
        REPORTER_BUCKET_SECRET: "s".repeat(32),
        REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
      },
    );
    assert.equal(response.status, 503);
    assert.equal(response.headers.get("retry-after"), "300");
    assert.equal(commits, 0);
  } finally {
    globalThis.fetch = originalFetch;
    console.error = originalError;
  }
});

test("an oversized body without a Content-Length is refused before it is all read", async () => {
  let pulled = 0;
  const chunk = new TextEncoder().encode(" ".repeat(4096));
  const body = new ReadableStream({
    pull(controller) {
      pulled += 1;
      if (pulled > 100) controller.close();
      else controller.enqueue(chunk);
    },
  });
  const request = new Request("https://reports.example", {
    method: "POST",
    headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.60" },
    body,
    duplex: "half",
  });
  assert.equal(request.headers.get("content-length"), null);
  const response = await worker.fetch(request, {
    RATE_LIMIT: createMockKV(),
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
  });
  assert.equal(response.status, 413);
  assert.ok(pulled < 10, `read ${pulled} of 100 chunks`);
});

test("rate limiter fails closed when KV is not bound", async () => {
  const rl = await checkRateLimit("1.2.3.4", {});
  assert.equal(rl.allowed, false);
  assert.equal(rl.configurationError, true);

  const rl2 = await checkRateLimit("1.2.3.4", null);
  assert.equal(rl2.allowed, false);
  assert.equal(rl2.configurationError, true);

  const localOnly = await checkRateLimit("1.2.3.4", { ALLOW_UNLIMITED_REPORTS: "true" });
  assert.equal(localOnly.allowed, true);
});

test("dedup rejects same IP + number only after the report is recorded", async () => {
  const kv = createMockKV();
  const env = { RATE_LIMIT: kv };

  const first = await checkDedup("1.2.3.4", "+12125551234", "spam", env);
  assert.equal(first, false, "first report should not be a duplicate");

  // checkDedup is read-only: until recordDedup runs (i.e. the GitHub PUT
  // succeeded), a retry after a failed store must NOT be treated as a dupe.
  const retryAfterFailedStore = await checkDedup("1.2.3.4", "+12125551234", "spam", env);
  assert.equal(retryAfterFailedStore, false, "unrecorded report must be retryable");

  await recordDedup("1.2.3.4", "+12125551234", "spam", env);
  const second = await checkDedup("1.2.3.4", "+12125551234", "spam", env);
  assert.equal(second, true, "same IP + number should be a duplicate once recorded");
});

test("dedup allows same number from different IP", async () => {
  const kv = createMockKV();
  const env = { RATE_LIMIT: kv };

  await recordDedup("1.2.3.4", "+12125551234", "spam", env);
  const result = await checkDedup("5.6.7.8", "+12125551234", "spam", env);
  assert.equal(result, false, "different IP should not be a duplicate");
});

test("dedup allows same IP for different numbers", async () => {
  const kv = createMockKV();
  const env = { RATE_LIMIT: kv };

  await recordDedup("1.2.3.4", "+12125551234", "spam", env);
  const result = await checkDedup("1.2.3.4", "+14155551234", "spam", env);
  assert.equal(result, false, "different number should not be a duplicate");
});

test("a corrective not_spam report is not a duplicate of the report it corrects", async () => {
  const env = { RATE_LIMIT: createMockKV() };

  await recordDedup("1.2.3.4", "+12125551234", "spam", env);

  assert.equal(await checkDedup("1.2.3.4", "+12125551234", "spam", env), true);
  assert.equal(await checkDedup("1.2.3.4", "+12125551234", "not_spam", env), false);
});

test("another spam type is the same vote, so it's a duplicate too", async () => {
  // The merge counts a reporter once a day per number whichever type it picks.
  // Keyed on the type, one address could store a number once for each of them.
  const env = { RATE_LIMIT: createMockKV() };

  await recordDedup("1.2.3.4", "+12125551234", "spam", env);

  for (const type of ["robocall", "scam", "telemarketer", "debt_collector", "sms_spam", "ai_voice", "unknown"]) {
    assert.equal(await checkDedup("1.2.3.4", "+12125551234", type, env), true, type);
  }
});

test("a dedup marker lasts to the next UTC midnight, and at least five minutes", () => {
  assert.equal(dedupTtl(Date.UTC(2026, 10, 24, 10, 0, 0)), 14 * 60 * 60);
  assert.equal(dedupTtl(Date.UTC(2026, 10, 24, 0, 0, 0)), 24 * 60 * 60);
  assert.equal(dedupTtl(Date.UTC(2026, 10, 24, 23, 54, 59)), 301);
  assert.equal(dedupTtl(Date.UTC(2026, 10, 24, 23, 58, 0)), 300);
  assert.equal(dedupTtl(Date.UTC(2026, 10, 24, 23, 59, 59, 500)), 300);
});

test("a marker the five-minute Worker wrote answers with that window", async () => {
  // Markers written before this change hold "1" and are gone five minutes after the deploy.
  const kv = createMockKV();
  await kv.put(`dedup:${clientKey("1.2.3.4", 64)}:spam:+12125551234`, "1", { expirationTtl: 300 });

  assert.equal(await duplicateRetryAfter("1.2.3.4", "+12125551234", "spam", { RATE_LIMIT: kv }), 300);
  assert.equal(await duplicateRetryAfter("1.2.3.4", "+12125551234", "not_spam", { RATE_LIMIT: kv }), 0);
});

test("dedup covers every address in one IPv6 /64 and no other /64", async () => {
  const env = { RATE_LIMIT: createMockKV() };

  await recordDedup("2001:db8:1:2::a", "+12125551234", "spam", env);

  assert.equal(await checkDedup("2001:db8:1:2:ffff::b", "+12125551234", "spam", env), true);
  assert.equal(await checkDedup("2001:db8:1:3::a", "+12125551234", "spam", env), false);
});

test("dedup only permits missing KV behind the explicit local flag", async () => {
  const localEnv = { ALLOW_UNLIMITED_REPORTS: "true" };
  await recordDedup("1.2.3.4", "+12125551234", "spam", localEnv);
  const result = await checkDedup("1.2.3.4", "+12125551234", "spam", localEnv);
  assert.equal(result, false);
});

test("dedup fails closed when KV is not bound", async () => {
  await assert.rejects(checkDedup("1.2.3.4", "+12125551234", "spam", {}), /RATE_LIMIT/);
  await assert.rejects(recordDedup("1.2.3.4", "+12125551234", "spam", {}), /RATE_LIMIT/);
});

// ── IPv6 prefix keying ────────────────────────────────────────────────
// One IPv6 subscriber holds a /64 at least, so a full-address key let one
// line act as endless distinct clients and "reporters".

test("an IPv6 client is keyed by its /64 and bucketed by its /48", () => {
  assert.equal(clientKey("2001:db8:abcd:12::1", 64), clientKey("2001:0DB8:abcd:0012:ffff:ffff:ffff:ffff", 64));
  assert.notEqual(clientKey("2001:db8:abcd:12::1", 64), clientKey("2001:db8:abcd:13::1", 64));
  assert.equal(clientKey("2001:db8:abcd:12::1", 48), clientKey("2001:db8:abcd:ff00::1", 48));
  assert.notEqual(clientKey("2001:db8:abcd::1", 48), clientKey("2001:db8:abce::1", 48));
  assert.equal(clientKey("2001:db8::", 64), clientKey("2001:0db8:0000:0000:0000:0000:0000:0000", 64));
  assert.equal(clientKey("2001:db8:abcd:12::1", 64), "2001:0db8:abcd:0012::/64");
});

test("IPv4 keys are unchanged, including an IPv4 address in IPv6-mapped form", () => {
  assert.equal(clientKey("203.0.113.7", 64), "203.0.113.7");
  assert.equal(clientKey(" 203.0.113.7 ", 48), "203.0.113.7");
  assert.equal(clientKey("::ffff:203.0.113.7", 64), "203.0.113.7");
  assert.equal(clientKey("::ffff:cb00:7107", 64), "203.0.113.7");
});

test("two addresses in one IPv6 /64 share a rate-limit key", async () => {
  const calls = [];
  const limiterEnv = {
    REPORT_LIMITER: {
      async limit({ key }) {
        calls.push(key);
        return { success: true };
      },
    },
  };
  await checkRateLimit("2001:db8:1:2::a", limiterEnv);
  await checkRateLimit("2001:db8:1:2:ffff:ffff:ffff:b", limiterEnv);
  assert.equal(calls.length, 2);
  assert.equal(calls[0], calls[1]);

  // The KV fallback counts them together too.
  const kvEnv = { RATE_LIMIT: createMockKV() };
  for (let i = 1; i <= 5; i++) {
    assert.equal((await checkRateLimit(`2001:db8:1:2::${i}`, kvEnv)).allowed, true);
  }
  assert.equal((await checkRateLimit("2001:db8:1:2::99", kvEnv)).allowed, false);
  assert.equal((await checkRateLimit("2001:db8:1:3::1", kvEnv)).allowed, true);
});

test("two /64s in one /48 share a reporter bucket and another /48 does not", async () => {
  const secret = "s".repeat(32);
  const at = "2026-08-01T08:00:00Z";
  const first = await deriveReporterBucket("2001:db8:abcd:1::1", at, secret);
  const second = await deriveReporterBucket("2001:db8:abcd:2::1", at, secret);
  const elsewhere = await deriveReporterBucket("2001:db8:abce:1::1", at, secret);

  assert.equal(first, second);
  assert.notEqual(first, elsewhere);
});

test("devices on one carrier /48 get their own device bucket but share the group", async () => {
  const secret = "s".repeat(32);
  const at = "2026-08-01T08:00:00Z";
  const phone = await deriveReporterDevice("2001:db8:abcd:1::1", at, secret);
  const samePhone = await deriveReporterDevice("2001:db8:abcd:1::ff", at, secret);
  const otherPhone = await deriveReporterDevice("2001:db8:abcd:2::1", at, secret);

  assert.match(phone, /^[a-f0-9]{16}$/);
  assert.equal(phone, samePhone);
  assert.notEqual(phone, otherPhone);
  assert.equal(
    await deriveReporterBucket("2001:db8:abcd:1::1", at, secret),
    await deriveReporterBucket("2001:db8:abcd:2::1", at, secret),
  );
});

test("a device bucket never equals a group bucket, even for an IPv4 address", async () => {
  const secret = "s".repeat(32);
  const at = "2026-08-01T08:00:00Z";
  assert.notEqual(await deriveReporterDevice("203.0.113.7", at, secret), await deriveReporterBucket("203.0.113.7", at, secret));
  assert.notEqual(
    await deriveReporterDevice("2001:db8:abcd:1::1", at, secret),
    await deriveReporterBucket("2001:db8:abcd:1::1", at, secret),
  );
  assert.notEqual(
    await deriveReporterDevice("203.0.113.7", at, secret),
    await deriveReporterDevice("203.0.113.7", "2026-08-02T08:00:00Z", secret),
  );
});

test("an IPv4 reporter bucket is the one it has always been", async () => {
  // A deploy that changed IPv4 buckets would split one day's reporters in two.
  const secret = "s".repeat(32);
  const expected = createHmac("sha256", secret).update("v1:2026-08-01:203.0.113.7").digest("hex").slice(0, 16);

  assert.equal(await deriveReporterBucket("203.0.113.7", "2026-08-01T08:00:00Z", secret), expected);
});

test("report environment requires every production abuse-control binding", () => {
  const missing = validateReportEnvironment({});
  assert.equal(missing.ready, false);
  assert.deepEqual(missing.missing, ["RATE_LIMIT", "GITHUB_TOKEN", "REPORTER_BUCKET_SECRET", "REPORT_SEAL_PUBLIC_KEY"]);

  const ready = validateReportEnvironment({
    RATE_LIMIT: createMockKV(),
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
  });
  assert.deepEqual(ready, { ready: true, missing: [] });
});

test("reporter buckets are stable within a day and rotate across days", async () => {
  const secret = "s".repeat(32);
  const morning = await deriveReporterBucket("203.0.113.7", "2026-08-01T08:00:00Z", secret);
  const evening = await deriveReporterBucket("203.0.113.7", "2026-08-01T22:00:00Z", secret);
  const nextDay = await deriveReporterBucket("203.0.113.7", "2026-08-02T08:00:00Z", secret);
  const otherReporter = await deriveReporterBucket("203.0.113.8", "2026-08-01T08:00:00Z", secret);

  assert.match(morning, /^[a-f0-9]{16}$/);
  assert.equal(morning, evening);
  assert.notEqual(morning, nextDay);
  assert.notEqual(morning, otherReporter);
});

test("POST rejects browser and non-JSON submissions before touching storage", async () => {
  const env = {
    RATE_LIMIT: createMockKV(),
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
  };
  const browserResponse = await worker.fetch(
    new Request("https://reports.example", {
      method: "POST",
      headers: { "content-type": "application/json", origin: "https://attacker.example" },
      body: JSON.stringify({ number: "+12122340101", type: "spam" }),
    }),
    env,
  );
  assert.equal(browserResponse.status, 403);
  assert.equal(browserResponse.headers.get("access-control-allow-origin"), null);

  const textResponse = await worker.fetch(
    new Request("https://reports.example", {
      method: "POST",
      headers: { "content-type": "text/plain" },
      body: JSON.stringify({ number: "+12122340101", type: "spam" }),
    }),
    env,
  );
  assert.equal(textResponse.status, 415);
});

test("POST fails closed when production bindings are missing", async () => {
  const response = await worker.fetch(
    new Request("https://reports.example", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ number: "+12122340101", type: "spam" }),
    }),
    {},
  );
  assert.equal(response.status, 503);
});

test("POST rejects missing client identity before touching KV", async () => {
  const kv = createMockKV();
  const response = await worker.fetch(
    new Request("https://reports.example", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ number: "+12122340101", type: "spam" }),
    }),
    {
      RATE_LIMIT: kv,
      GITHUB_TOKEN: "test-token",
      REPORTER_BUCKET_SECRET: "s".repeat(32),
      REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
    },
  );
  assert.equal(response.status, 400);
  assert.equal(kv._store.size, 0);
});

test("POST returns 503 for corrupt KV state and 400 for malformed JSON", async () => {
  const kv = createMockKV();
  kv._store.set("rl:203.0.113.41", { value: "not-json" });
  const env = {
    RATE_LIMIT: kv,
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
  };
  const stateFailure = await worker.fetch(
    new Request("https://reports.example", {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "cf-connecting-ip": "203.0.113.41",
      },
      body: JSON.stringify({ number: "+12122340101", type: "spam" }),
    }),
    env,
  );
  assert.equal(stateFailure.status, 503);

  const malformedRequest = await worker.fetch(
    new Request("https://reports.example", {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "cf-connecting-ip": "203.0.113.42",
      },
      body: "{not-json",
    }),
    env,
  );
  assert.equal(malformedRequest.status, 400);
});

test("a dedup-write failure after the report is stored still returns success", async () => {
  // The report is already committed, so a 500 would make the app submit it again.
  const kv = createMockKV();
  const put = kv.put.bind(kv);
  kv.put = async (key, value, options) => {
    if (key.startsWith("dedup:")) throw new Error("KV write failed");
    return put(key, value, options);
  };
  const originalFetch = globalThis.fetch;
  const originalError = console.error;
  let commits = 0;
  const errors = [];
  globalThis.fetch = async () => {
    commits += 1;
    return new Response("{}", { status: 201 });
  };
  console.error = (...args) => errors.push(args.join(" "));
  try {
    const response = await worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.60" },
        body: JSON.stringify({ number: "+12122340101", type: "spam" }),
      }),
      { RATE_LIMIT: kv, GITHUB_TOKEN: "test-token", REPORTER_BUCKET_SECRET: "s".repeat(32), REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY },
    );
    assert.equal(response.status, 200);
    assert.equal(commits, 1);
    assert.equal(errors.some((line) => line.includes("dedup marker")), true);
  } finally {
    globalThis.fetch = originalFetch;
    console.error = originalError;
  }
});

test("the landing page example is a number the plausibility check accepts", async () => {
  // A copied 555 example is refused as invalid, and the fictional 555-01XX
  // range is refused with every other 555 exchange.
  const page = await (await worker.fetch(new Request("https://reports.example"), {})).text();
  const example = page.match(/"number":"(\+\d+)"/)?.[1];

  assert.ok(example, "the landing page shows an example request");
  assert.equal(isPlausibleReportNumber(normalizePhoneNumberForReport(example)), true);
});

test("stored reports carry only a daily reporter bucket, never an IP", async () => {
  const originalFetch = globalThis.fetch;
  let githubPayload;
  globalThis.fetch = async (_url, options) => {
    githubPayload = JSON.parse(options.body);
    return new Response("{}", { status: 201 });
  };
  try {
    const response = await worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: {
          "content-type": "application/json",
          "cf-connecting-ip": "203.0.113.7",
        },
        body: JSON.stringify({ number: "+12122340101", type: "spam" }),
      }),
      {
        RATE_LIMIT: createMockKV(),
        GITHUB_TOKEN: "test-token",
        REPORTER_BUCKET_SECRET: "s".repeat(32),
        REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
      },
    );
    assert.equal(response.status, 200);
    const { report } = await openSealed(githubPayload.content);
    assert.match(report.reporter_bucket, /^[a-f0-9]{16}$/);
    assert.match(report.reporter_device, /^[a-f0-9]{16}$/);
    assert.equal(JSON.stringify(report).includes("203.0.113.7"), false);
    assert.equal(atob(githubPayload.content).includes("203.0.113.7"), false);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("report ids are checked and lowercased", () => {
  assert.equal(validatedReportId("3F1C9A52-7D4E-4B8A-9C1D-2E5F6A7B8C9D"), "3f1c9a52-7d4e-4b8a-9c1d-2e5f6a7b8c9d");
  assert.equal(validatedReportId("not-an-id"), "");
  assert.equal(validatedReportId(42), "");
});

test("a report resent under its id from another network is a duplicate", async () => {
  const env = { RATE_LIMIT: createMockKV() };
  const id = "3f1c9a52-7d4e-4b8a-9c1d-2e5f6a7b8c9d";

  await recordDedup("2001:db8:1:2::a", "+12122340101", "spam", env, id);

  // Wi-Fi to cellular is another /64, so only the id can recognise the resend.
  assert.equal(await checkDedup("198.51.100.9", "+12122340101", "spam", env, id), true);
  assert.equal(await checkDedup("198.51.100.9", "+12122340101", "spam", env, "0b1c2d3e-4f5a-4b6c-8d7e-9f0a1b2c3d4e"), false);
  assert.equal(await checkDedup("198.51.100.9", "+12122340101", "spam", env), false);
});

/**
 * POSTs one report through the whole handler, with GitHub played by `answer`.
 * A request with an `at` (epoch ms) arrives at that moment: the clock is faked
 * for the whole run, and the KV stub expires its keys by the same clock.
 * `held` serves a held-numbers file: a list of numbers, "fail" for an error, or
 * a function of the fetch count returning either. `log` collects console.log.
 */
/** A Durable Object state whose storage.sql is an in-memory SQLite database, with the alarm API. */
function sqliteState() {
  const db = new DatabaseSync(":memory:");
  const cost = { calls: 0, rows: 0 };
  const storage = {
    alarm: null,
    sql: {
      exec(query, ...bindings) {
        const statement = db.prepare(query);
        if (statement.columns().length > 0) {
          const rows = statement.all(...bindings);
          return { toArray: () => rows };
        }
        cost.rows += Number(statement.run(...bindings).changes);
        return { toArray: () => [] };
      },
    },
    async getAlarm() {
      return storage.alarm;
    },
    async setAlarm(at) {
      storage.alarm = at;
    },
  };
  return { storage, db, cost };
}

/** REPORT_MARKERS as the Worker sees it: every name reaches the one ReportMarkers object. */
function markerNamespace() {
  const state = sqliteState();
  const markers = new ReportMarkers(state);
  const names = new Set();
  return {
    markers,
    state,
    names,
    /** Calls to the object and rows it wrote, deletes included, as the free tier counts them. */
    cost: state.cost,
    namespace: {
      idFromName(name) {
        state.cost.calls += 1;
        names.add(name);
        return name;
      },
      get() {
        return { fetch: (url, init) => markers.fetch(new Request(url, init)) };
      },
    },
    rows: (table) => state.db.prepare(`SELECT * FROM ${table} ORDER BY 1, 2`).all().map((row) => ({ ...row })),
  };
}

/** Marker keys in a KV stub (the burst counter's keys aren't markers). */
function kvMarkerKeys(kv) {
  return [...kv._store.keys()].filter((key) => key.startsWith("dedup:") || key.startsWith("ban:"));
}

async function postReports(requests, answer, { held, log, markers, before, after, env: extraEnv } = {}) {
  const originalFetch = globalThis.fetch;
  const originalError = console.error;
  const originalLog = console.log;
  const stored = [];
  // A fresh URL per run, so the Worker's cached list from another test never answers.
  const heldUrl = held === undefined ? undefined : `https://held.example/${randomUUID()}.json`;
  let heldFetches = 0;
  globalThis.fetch = async (url, options) => {
    if (url === heldUrl) {
      const list = typeof held === "function" ? held(heldFetches++) : (heldFetches++, held);
      if (list === "fail") return new Response("unavailable", { status: 503 });
      return Response.json({ about: "test", held: list.map((number) => ({ number, held_at: "2026-11-24", note: "test" })) });
    }
    const status = answer(stored.length);
    if (status === 201) stored.push((await openSealed(JSON.parse(options.body).content)).report);
    return new Response("{}", { status });
  };
  console.error = () => {};
  console.log = log ? (...args) => log.push(args.join(" ")) : () => {};
  const env = {
    RATE_LIMIT: createMockKV(),
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
    ...extraEnv,
  };
  if (heldUrl) env.HELD_NUMBERS_URL = heldUrl;
  const store = markers ? markerNamespace() : null;
  if (store) env.REPORT_MARKERS = store.namespace;
  const timed = requests.some((request) => request.at !== undefined);
  if (timed) mock.timers.enable({ apis: ["Date"], now: requests[0].at });
  try {
    if (before) await before(env);
    const responses = [];
    for (const { ip, body, at, ua } of requests) {
      if (at !== undefined) mock.timers.setTime(at);
      const response = await worker.fetch(
        new Request("https://reports.example", {
          method: "POST",
          headers: { "content-type": "application/json", "cf-connecting-ip": ip, ...(ua ? { "user-agent": ua } : {}) },
          body: JSON.stringify(body),
        }),
        env,
      );
      responses.push({
        status: response.status,
        body: await response.json(),
        retryAfter: response.headers.get("Retry-After"),
      });
    }
    if (after) await after(env);
    return { responses, stored, heldFetches, kv: env.RATE_LIMIT, store };
  } finally {
    if (timed) mock.timers.reset();
    globalThis.fetch = originalFetch;
    console.error = originalError;
    console.log = originalLog;
  }
}

test("a day at the Worker-wide limit stays inside the free tier's object calls and written rows", async () => {
  const at = Date.UTC(2026, 11, 30, 12);
  const ip = "203.0.113.90";
  const report = (n) => ({ ip, at, body: { number: `+1212234010${n}`, type: "spam", report_id: randomUUID() } });
  /** What `requests` cost the two objects, the sweep of their markers a week later included. */
  const cost = async (requests, { limited = false, held } = {}) => {
    const store = markerNamespace();
    const counter = counterNamespace();
    const { responses } = await postReports(requests, () => 201, {
      held,
      env: {
        REPORT_MARKERS: store.namespace,
        REPORT_GLOBAL_COUNTER: counter,
        ...(limited ? { REPORT_LIMITER: { async limit() { return { success: false }; } } } : {}),
      },
      after: async () => {
        mock.timers.setTime(at + 8 * 24 * 3600 * 1000);
        await store.markers.alarm();
      },
    });
    return { statuses: responses.map((r) => r.status), calls: store.cost.calls + counter.names.length, rows: store.cost.rows };
  };

  const first = report(1);
  const accepted = await cost([first]);
  assert.deepEqual(accepted, { statuses: [200], calls: 5, rows: 6 });
  const repeated = await cost([first, first]);
  assert.deepEqual(repeated, { statuses: [200, 429], calls: 5 + 3, rows: 6 + 1 });
  // The held number bans its sender (a marker, swept later), and the second report is that banned client's.
  const held = await cost([report(2), report(3)], { held: ["+12122340102"] });
  assert.deepEqual(held, { statuses: [200, 200], calls: 3 + 3, rows: 3 + 1 });
  assert.deepEqual(await cost([report(4)], { limited: true }), { statuses: [429], calls: 0, rows: 0 });

  const perDay = 10 * 24 * 60;
  const repeats = 5_000;
  assert.ok(perDay * accepted.calls + repeats * (repeated.calls - accepted.calls) < 100_000);
  assert.ok(perDay * accepted.rows + repeats * (repeated.rows - accepted.rows) < 100_000);
});

test("a report whose store failed is stored when it's sent again", async () => {
  // The markers go in only after the PUT. Written any earlier, the resend would
  // be answered "already stored" and the app would drop a report GitHub never took.
  const report = { number: "+12122340101", type: "spam", report_id: "5c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f" };
  let calls = 0;
  const { responses, stored } = await postReports(
    [
      { ip: "203.0.113.70", body: report },
      { ip: "203.0.113.70", body: report },
    ],
    () => (calls++ === 0 ? 500 : 201),
  );

  assert.equal(responses[0].status, 500);
  assert.equal(responses[1].status, 200);
  assert.equal(stored.length, 1);
  assert.equal(stored[0].report_id, report.report_id);
});

test("a second report of a number from a shared address isn't answered as already stored", async () => {
  // A household or carrier NAT shares one client key. Only the report's own id
  // may say it's stored; anything else is a plain "try later", which the app retries.
  const report = (id) => ({ number: "+12122340101", type: "spam", report_id: id });
  const { responses, stored } = await postReports(
    [
      { ip: "203.0.113.80", body: report("6d2e3f4a-5b6c-4d7e-8f9a-0b1c2d3e4f5a") },
      { ip: "203.0.113.80", body: report("7e3f4a5b-6c7d-4e8f-9a0b-1c2d3e4f5a6b") },
    ],
    () => 201,
  );

  assert.equal(responses[0].status, 200);
  assert.equal(responses[1].status, 429);
  assert.equal(responses[1].body.already_stored, undefined);
  assert.equal(stored.length, 1);
});

for (const markers of [false, true]) {
  const where = markers ? "the marker store" : "KV";

  test(`one address stores a number once a UTC day, whatever type or report id comes with it (${where})`, async () => {
    // What this stops: one address sending the same numbers every ten minutes
    // with a new report id each time. The merge counts that address once a day
    // per number, so only the first report of the day is worth a commit.
    const report = (type) => ({ number: "+12122340101", type, report_id: randomUUID() });
    const { responses, stored, kv } = await postReports(
      [
        { at: Date.UTC(2026, 10, 24, 10, 0, 0), ip: "203.0.113.81", body: report("spam") },
        { at: Date.UTC(2026, 10, 24, 10, 6, 0), ip: "203.0.113.81", body: report("spam") },
        { at: Date.UTC(2026, 10, 24, 18, 30, 0), ip: "203.0.113.81", body: report("robocall") },
        { at: Date.UTC(2026, 10, 24, 18, 31, 0), ip: "203.0.113.81", body: report("not_spam") },
        { at: Date.UTC(2026, 10, 24, 18, 32, 0), ip: "203.0.113.82", body: report("spam") },
        { at: Date.UTC(2026, 10, 25, 0, 0, 1), ip: "203.0.113.81", body: report("spam") },
      ],
      () => 201,
      { markers },
    );

    assert.deepEqual(
      responses.map((response) => response.status),
      [200, 429, 429, 200, 200, 200],
    );
    // Six minutes in, past the old five-minute window, with the rest of the day still to wait.
    assert.equal(responses[1].retryAfter, String(14 * 60 * 60 - 6 * 60));
    assert.equal(responses[1].body.already_stored, undefined);
    assert.equal(responses[2].retryAfter, String(5 * 60 * 60 + 30 * 60));
    assert.deepEqual(
      stored.map((entry) => [entry.type, entry.reported_at.slice(0, 10)]),
      [
        ["spam", "2026-11-24"],
        ["not_spam", "2026-11-24"],
        ["spam", "2026-11-24"],
        ["spam", "2026-11-25"],
      ],
    );
    if (markers) assert.deepEqual(kvMarkerKeys(kv), [], "with the marker store bound, KV holds no markers");
  });

  test(`a held number is answered as stored and dropped, and its sender is banned for the UTC day (${where})`, async () => {
    // From 2026-11-23 a script sent five +86 mobiles from changing addresses
    // with a made-up report id each time. Answering it exactly as a stored
    // report leaves it nothing to change.
    const flooded = "+8615017944158";
    const report = (number, type = "spam") => ({ number, type, report_id: randomUUID() });
    const log = [];
    const { responses, stored, kv } = await postReports(
      [
        { at: Date.UTC(2026, 10, 24, 18, 0, 0), ip: "203.0.113.91", body: report("+86 150 1794 4158") },
        { at: Date.UTC(2026, 10, 24, 18, 1, 0), ip: "203.0.113.91", body: report("+12122340111") },
        { at: Date.UTC(2026, 10, 24, 18, 2, 0), ip: "203.0.113.91", body: report("+12122340112", "not_spam") },
        { at: Date.UTC(2026, 10, 24, 18, 3, 0), ip: "2001:db8:5:6::1", body: report(flooded, "not_spam") },
        { at: Date.UTC(2026, 10, 24, 18, 4, 0), ip: "2001:db8:5:6:ffff::2", body: report("+12122340113") },
        { at: Date.UTC(2026, 10, 24, 18, 5, 0), ip: "2001:db8:5:7::1", body: report("+12122340113") },
        { at: Date.UTC(2026, 10, 24, 18, 6, 0), ip: "203.0.113.92", body: report("+12122340111") },
        { at: Date.UTC(2026, 10, 25, 0, 0, 1), ip: "203.0.113.91", body: report("+12122340111") },
      ],
      () => 201,
      { held: [flooded, "not a number"], log, markers },
    );

    for (const response of responses) {
      assert.equal(response.status, 200);
      assert.equal(response.body.success, true);
      assert.equal(response.body.error, undefined);
    }
    assert.equal(responses[0].body.number, flooded);
    // Only another network, and the banned one after UTC midnight, get stored.
    assert.deepEqual(
      stored.map((entry) => [entry.number, entry.reported_at.slice(0, 10)]),
      [
        ["+12122340113", "2026-11-24"],
        ["+12122340111", "2026-11-24"],
        ["+12122340111", "2026-11-25"],
      ],
    );
    assert.equal(log.filter((line) => line.startsWith("dropped report: held number")).length, 2);
    assert.equal(log.filter((line) => line.startsWith("dropped report: banned client")).length, 3);
    assert.equal(log.some((line) => /203\.0\.113|2001:db8/.test(line)), false, "a log line must not carry the address");
    for (const number of [flooded, "+12122340111", "+12122340112", "+12122340113"]) {
      assert.equal(log.some((line) => line.includes(number.slice(1))), false, `a log line must not carry ${number}`);
    }
    if (markers) assert.deepEqual(kvMarkerKeys(kv), [], "with the marker store bound, KV holds no markers");
  });
}

test("the held list is read every five minutes, and a failed read keeps the last one", async () => {
  const report = (number) => ({ number, type: "spam", report_id: randomUUID() });
  const at = (minute) => Date.UTC(2026, 10, 24, 18, minute, 0);
  const { responses, stored, heldFetches } = await postReports(
    [
      { at: at(0), ip: "203.0.113.101", body: report("+12122340121") },
      { at: at(4), ip: "203.0.113.102", body: report("+12122340121") },
      { at: at(6), ip: "203.0.113.103", body: report("+12122340121") },
      { at: at(12), ip: "203.0.113.104", body: report("+12122340121") },
    ],
    () => 201,
    // First read: no holds. Second: the number is held. Then GitHub fails.
    { held: (count) => (count === 0 ? [] : count === 1 ? ["+12122340121"] : "fail") },
  );

  assert.deepEqual(responses.map((response) => response.status), [200, 200, 200, 200]);
  assert.deepEqual(stored.map((entry) => entry.number), ["+12122340121", "+12122340121"]);
  assert.equal(heldFetches, 3, "one read at the start, one at six minutes, one at twelve");
});

test("a held list that never loads leaves every report to the merge", async () => {
  const { responses, stored } = await postReports(
    [{ ip: "203.0.113.111", body: { number: "+8615017944158", type: "spam", report_id: randomUUID() } }],
    () => 201,
    { held: "fail" },
  );

  assert.equal(responses[0].status, 200);
  assert.equal(stored.length, 1);
});

test("held numbers files are read for their numbers only", () => {
  assert.deepEqual(
    [...heldNumbersFrom({ held: [{ number: "+86 150 1794 4158" }, { number: "+1555" }, { number: 12 }, null, {}] })],
    ["+8615017944158"],
  );
  assert.deepEqual([...heldNumbersFrom({ held: "nope" })], []);
  assert.deepEqual([...heldNumbersFrom(null)], []);
});

test("a report just before midnight still holds its number for five minutes", async () => {
  const report = () => ({ number: "+12122340101", type: "spam", report_id: randomUUID() });
  const { responses, stored } = await postReports(
    [
      { at: Date.UTC(2026, 10, 24, 23, 58, 0), ip: "203.0.113.83", body: report() },
      { at: Date.UTC(2026, 10, 25, 0, 1, 0), ip: "203.0.113.83", body: report() },
      { at: Date.UTC(2026, 10, 25, 0, 3, 1), ip: "203.0.113.83", body: report() },
    ],
    () => 201,
  );

  assert.deepEqual(
    responses.map((response) => response.status),
    [200, 429, 200],
  );
  assert.equal(responses[1].retryAfter, "120");
  assert.equal(stored.length, 2);
});

test("a stored report keeps its id, and its resend is answered as already stored", async () => {
  const originalFetch = globalThis.fetch;
  const payloads = [];
  globalThis.fetch = async (_url, options) => {
    payloads.push(JSON.parse(options.body));
    return new Response("{}", { status: 201 });
  };
  const env = { RATE_LIMIT: createMockKV(), GITHUB_TOKEN: "test-token", REPORTER_BUCKET_SECRET: "s".repeat(32), REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY };
  const send = (ip) =>
    worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": ip },
        body: JSON.stringify({ number: "+12122340101", type: "spam", report_id: "3f1c9a52-7d4e-4b8a-9c1d-2e5f6a7b8c9d" }),
      }),
      env,
    );
  try {
    const first = await send("203.0.113.7");
    const resend = await send("198.51.100.9");

    assert.equal(first.status, 200);
    assert.equal((await openSealed(payloads[0].content)).report.report_id, "3f1c9a52-7d4e-4b8a-9c1d-2e5f6a7b8c9d");
    assert.equal(resend.status, 429);
    assert.equal((await resend.json()).already_stored, true);
    assert.equal(payloads.length, 1, "the resend is not stored again");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("githubRetryAfter reads GitHub's rate limit signals and nothing else", () => {
  const github = (status, headers = {}) => new Response("", { status, headers });
  const now = 1_700_000_000_000;

  assert.equal(githubRetryAfter(github(403, { "retry-after": "120" }), ""), 120);
  assert.equal(githubRetryAfter(github(429, { "retry-after": "7200" }), ""), 3600, "capped at an hour");
  assert.equal(
    githubRetryAfter(github(403, { "x-ratelimit-remaining": "0", "x-ratelimit-reset": String(now / 1000 + 30) }), "", now),
    30,
  );
  assert.equal(githubRetryAfter(github(403), '{"message":"You have exceeded a secondary rate limit."}'), 60);
  assert.equal(githubRetryAfter(github(429), ""), 60);
  assert.equal(githubRetryAfter(github(403), '{"message":"Resource not accessible by personal access token"}'), null);
  assert.equal(githubRetryAfter(github(403, { "x-ratelimit-remaining": "4999" }), ""), null);
  assert.equal(githubRetryAfter(github(500, { "retry-after": "60" }), ""), null);
});

test("a token GitHub refuses is answered as unavailable, and a GitHub rate limit passes its wait on", async () => {
  // A refused token stays refused until it's replaced, so a quick retry
  // only spends the phone's attempts. A rate limit tells the app how long to wait.
  const originalFetch = globalThis.fetch;
  const answers = [
    () => new Response('{"message":"Resource not accessible by personal access token"}', { status: 403 }),
    () => new Response('{"message":"Bad credentials"}', { status: 401 }),
    () => new Response('{"message":"API rate limit exceeded"}', { status: 403, headers: { "retry-after": "120" } }),
  ];
  let call = 0;
  globalThis.fetch = async () => answers[call++]();
  const env = { RATE_LIMIT: createMockKV(), GITHUB_TOKEN: "test-token", REPORTER_BUCKET_SECRET: "s".repeat(32), REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY };
  const send = (ip, number) =>
    worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": ip },
        body: JSON.stringify({ number, type: "spam" }),
      }),
      env,
    );
  try {
    const refused = await send("203.0.113.90", "+12122340101");
    const revoked = await send("192.0.2.90", "+12122340103");
    const limited = await send("198.51.100.90", "+12122340102");

    assert.equal(refused.status, 503);
    assert.equal(refused.headers.get("Retry-After"), "300");
    assert.equal(revoked.status, 503);
    assert.equal(revoked.headers.get("Retry-After"), "300");
    assert.equal(limited.status, 429);
    assert.equal(limited.headers.get("Retry-After"), "120");
    assert.equal(call, 3);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

function markerRequest(markers, body) {
  return markers.fetch(
    new Request("https://report-markers/ops", {
      method: "POST",
      body: typeof body === "string" ? body : JSON.stringify(body),
    }),
  );
}

test("the marker store writes, counts and reads in one round trip, and an expired marker reads as missing", async () => {
  let now = Date.UTC(2026, 10, 24, 23, 0, 0);
  const markers = new ReportMarkers(sqliteState(), {}, () => now);
  const ops = async (body) => {
    const response = await markerRequest(markers, body);
    assert.equal(response.status, 200);
    return (await response.json()).values;
  };

  assert.deepEqual(
    await ops({
      put: [
        { key: "a", value: "1", ttl: 60 },
        { key: "b", value: "x", ttl: 3600 },
      ],
      count: ["stored", "stored", "duplicate"],
      get: ["a", "b", "c"],
    }),
    { a: "1", b: "x", c: null },
  );
  now += 60 * 1000;
  assert.deepEqual(await ops({ get: ["a", "b"] }), { a: null, b: "x" });
  // A second put replaces the value and the lifetime.
  await ops({ put: [{ key: "b", value: "y", ttl: 2 * 3600 }] });
  now += 3600 * 1000;
  assert.deepEqual(await ops({ get: ["b"], count: ["held", "held_app"] }), { b: "y" });

  const counts = await (await markers.fetch(new Request("https://report-markers/counts"))).json();
  assert.deepEqual(counts, {
    days: {
      "2026-11-24": { duplicate: 1, stored: 2 },
      "2026-11-25": { held: 1, held_app: 1 },
    },
  });
});

test("the marker store refuses malformed operations whole, and answers nothing but /ops and /counts", async () => {
  const markers = new ReportMarkers(sqliteState());
  for (const body of [
    "{",
    { put: [{ key: "a", value: "1" }] },
    { put: [{ key: "a", value: "1", ttl: 0 }] },
    { put: [{ key: "a", value: "1", ttl: 1.5 }] },
    { put: [{ key: "a", value: "1", ttl: 7 * 24 * 60 * 60 + 1 }] },
    { put: [{ key: "a", value: 1, ttl: 60 }] },
    { put: [{ key: "k".repeat(257), value: "1", ttl: 60 }] },
    { count: ["visits"] },
    { get: [7] },
    { claim: [{ key: "a", value: "pending" }] },
    { claim: [{ key: "a", value: "pending", ttl: 7 * 24 * 60 * 60 + 1 }] },
    { release: ["a"] },
    { release: [{ key: "a", value: 1 }] },
  ]) {
    assert.equal((await markerRequest(markers, body)).status, 400, JSON.stringify(body));
  }
  assert.equal((await markerRequest(markers, { put: [{ key: "a", value: "1", ttl: 60 }], count: ["visits"] })).status, 400);
  assert.deepEqual((await (await markerRequest(markers, { get: ["a"] })).json()).values, { a: null }, "a refused batch writes nothing");
  const counts = await (await markers.fetch(new Request("https://report-markers/counts"))).json();
  assert.deepEqual(counts, { days: {} });

  assert.equal((await markers.fetch(new Request("https://report-markers/ops"))).status, 404);
  assert.equal((await markers.fetch(new Request("https://report-markers/counts", { method: "POST", body: "{}" }))).status, 404);
  assert.equal((await markers.fetch(new Request("https://report-markers/stats"))).status, 404);
});

test("the marker store takes a claim only where a key holds nothing, reads before it claims, and releases only its own value", async () => {
  let now = Date.UTC(2026, 10, 25, 12, 0, 0);
  const markers = new ReportMarkers(sqliteState(), {}, () => now);
  const ops = async (body) => {
    const response = await markerRequest(markers, body);
    assert.equal(response.status, 200);
    return (await response.json()).values;
  };
  const claim = (key, value) => ({ get: [key], claim: [{ key, value, ttl: 120 }] });

  assert.deepEqual(await ops(claim("id", "pending")), { id: null }, "the first claim reads nothing, so it holds the key");
  assert.deepEqual(await ops(claim("id", "other")), { id: "pending" }, "a second claim reads the first");
  assert.deepEqual(await ops({ get: ["id"] }), { id: "pending" }, "and takes nothing");
  // A stored marker isn't a claim's to replace, or a release's to drop.
  await ops({ put: [{ key: "id", value: "1", ttl: 3600 }] });
  assert.deepEqual(await ops(claim("id", "pending")), { id: "1" });
  assert.deepEqual(await ops({ release: [{ key: "id", value: "pending" }], get: ["id"] }), { id: "1" });

  // A claim whose request died lapses, and the next claim takes the key.
  assert.deepEqual(await ops(claim("dead", "pending")), { dead: null });
  now += 120 * 1000;
  assert.deepEqual(await ops(claim("dead", "pending")), { dead: null });
  assert.deepEqual(await ops({ get: ["dead"] }), { dead: "pending" });
  assert.deepEqual(await ops({ release: [{ key: "dead", value: "pending" }], get: ["dead"] }), { dead: null });
});

test("after each UTC midnight the marker store drops expired markers, and counts once they're 90 days old", async () => {
  const day = 24 * 60 * 60 * 1000;
  let now = Date.UTC(2026, 10, 24, 18, 0, 0);
  const state = sqliteState();
  const markers = new ReportMarkers(state, {}, () => now);
  const rows = (table) => state.db.prepare(`SELECT * FROM ${table}`).all().map((row) => ({ ...row }));
  // The runtime clears an alarm as it fires it.
  const fire = async (at) => {
    now = at;
    state.storage.alarm = null;
    await markers.alarm();
  };

  await markerRequest(markers, { get: ["a"] });
  assert.equal(state.storage.alarm, null, "a read sets no alarm");
  await markerRequest(markers, {
    put: [
      { key: "day", value: "1", ttl: 6 * 60 * 60 },
      { key: "week", value: "1", ttl: 7 * 24 * 60 * 60 },
    ],
    count: ["stored"],
  });
  assert.equal(state.storage.alarm, Date.UTC(2026, 10, 25, 0, 5, 0));

  await fire(Date.UTC(2026, 10, 25, 0, 5, 0));
  assert.deepEqual(rows("markers").map((row) => row.key), ["week"]);
  assert.equal(state.storage.alarm, Date.UTC(2026, 10, 26, 0, 5, 0), "rows are left, so it sweeps again the next night");

  await fire(Date.UTC(2026, 11, 2, 0, 5, 0));
  assert.deepEqual(rows("markers"), []);
  assert.equal(rows("daily_counts").length, 1);

  // The 90th day counting 2026-11-24 itself keeps it, the next one drops it.
  await fire(Date.UTC(2026, 10, 24) + 89 * day + 5 * 60 * 1000);
  assert.deepEqual(rows("daily_counts").map((row) => row.day), ["2026-11-24"]);
  now = Date.UTC(2026, 10, 24) + 90 * day;
  const counts = await (await markers.fetch(new Request("https://report-markers/counts"))).json();
  assert.deepEqual(counts, { days: {} }, "/counts leaves out a day past 90 even before the sweep");
  await fire(Date.UTC(2026, 10, 24) + 90 * day + 5 * 60 * 1000);
  assert.deepEqual(rows("daily_counts"), []);
  assert.equal(state.storage.alarm, null, "an empty store sets no alarm");
});

test("the Worker counts what became of each day's reports, and GET /stats shows that to the token only", async () => {
  const report = (number) => ({ number, type: "spam", report_id: randomUUID() });
  const flooded = "+8615017944158";
  const app = "okhttp/4.12.0";
  const at = (minute) => Date.UTC(2026, 10, 24, 10, minute, 0);
  const token = "t".repeat(40);
  const seen = {};
  const stats = (env, authorization) =>
    worker.fetch(new Request("https://reports.example/stats", { headers: authorization ? { authorization } : {} }), env);
  const { responses, store, kv } = await postReports(
    [
      { at: at(0), ip: "203.0.113.121", body: report("+12122340131"), ua: app },
      { at: at(1), ip: "203.0.113.121", body: report("+12122340131"), ua: app },
      { at: at(2), ip: "203.0.113.122", body: report(flooded), ua: app },
      { at: at(3), ip: "203.0.113.122", body: report("+12122340132"), ua: "curl/8.11.0" },
      { at: at(4), ip: "203.0.113.123", body: report(flooded), ua: "python-requests/2.32.3" },
      { at: at(5), ip: "203.0.113.123", body: report("+12122340133"), ua: app },
      { at: Date.UTC(2026, 10, 25, 9, 0, 0), ip: "203.0.113.121", body: report("+12122340131"), ua: app },
    ],
    () => 201,
    {
      held: [flooded],
      markers: true,
      env: { STATS_TOKEN: token },
      after: async (env) => {
        seen.none = await stats(env);
        seen.wrong = await stats(env, `Bearer ${"u".repeat(40)}`);
        seen.short = await stats(env, `Bearer ${token.slice(1)}`);
        seen.right = await stats(env, `Bearer ${token}`);
        seen.unset = await stats({ ...env, STATS_TOKEN: undefined }, "Bearer ");
        seen.noStore = await stats({ ...env, REPORT_MARKERS: undefined }, `Bearer ${token}`);
        seen.direct = await dailyCounts(env);
      },
    },
  );

  assert.deepEqual(responses.map((response) => response.status), [200, 429, 200, 200, 200, 200, 200]);
  const expected = {
    days: {
      "2026-11-24": { stored: 1, duplicate: 1, held: 2, held_app: 1, banned: 2, banned_app: 1 },
      "2026-11-25": { stored: 1 },
    },
  };
  assert.equal(seen.right.status, 200);
  assert.equal(seen.right.headers.get("Cache-Control"), "no-store");
  assert.deepEqual(await seen.right.json(), expected);
  assert.deepEqual(seen.direct, expected);
  for (const kinds of Object.values(expected.days)) {
    for (const kind of Object.keys(kinds)) assert.ok(DAILY_COUNT_KINDS.includes(kind), kind);
  }
  for (const name of ["none", "wrong", "short", "unset", "noStore"]) {
    assert.equal(seen[name].status, 404, name);
    assert.deepEqual(await seen[name].json(), { error: "Not found" }, name);
  }
  assert.deepEqual([...store.names], ["markers"], "every Worker instance reaches the one store");
  assert.deepEqual(kvMarkerKeys(kv), []);
  assert.equal(await dailyCounts({ RATE_LIMIT: createMockKV() }), null);
});

test("with the marker store bound, markers left in KV aren't read", async () => {
  const id = randomUUID();
  const report = { number: "+12122340141", type: "spam", report_id: id };
  const { responses, stored } = await postReports(
    [
      { at: Date.UTC(2026, 11, 3, 12, 0, 0), ip: "203.0.113.130", body: { ...report, report_id: randomUUID() } },
      { at: Date.UTC(2026, 11, 3, 12, 1, 0), ip: "203.0.113.132", body: { ...report, number: "+12122340142" } },
    ],
    () => 201,
    {
      markers: true,
      // What a KV-backed Worker would have left: a stored report's markers and a ban.
      before: async (env) => {
        await recordDedup("203.0.113.130", report.number, "spam", { RATE_LIMIT: env.RATE_LIMIT }, id);
        await env.RATE_LIMIT.put(`ban:${clientKey("203.0.113.132", 64)}`, "1", { expirationTtl: 3 * 24 * 60 * 60 });
      },
    },
  );

  assert.deepEqual(responses.map((response) => response.status), [200, 200]);
  assert.equal(stored.length, 2);
  assert.equal(stored[1].report_id, id);
});

test("a marker store that can't answer turns a report away before it's stored, and a failed record or count doesn't", async () => {
  const failing = (fails) => {
    const store = markerNamespace();
    return {
      idFromName: store.namespace.idFromName,
      get: () => ({
        fetch: async (url, init) =>
          fails(JSON.parse(init?.body ?? "{}")) ? new Response("down", { status: 500 }) : store.markers.fetch(new Request(url, init)),
      }),
    };
  };
  const report = (number) => ({ number, type: "spam", report_id: randomUUID() });
  const flooded = "+8615017944158";

  const down = await postReports([{ ip: "203.0.113.141", body: report("+12122340151") }], () => 201, {
    env: { REPORT_MARKERS: failing(() => true) },
  });
  assert.equal(down.responses[0].status, 500);
  assert.equal(down.stored.length, 0);

  const writesFail = await postReports(
    [
      { ip: "203.0.113.142", body: report("+12122340152") },
      { ip: "203.0.113.143", body: report(flooded) },
    ],
    () => 201,
    { held: [flooded], env: { REPORT_MARKERS: failing((ops) => ops.put?.length > 0 || ops.count?.length > 0) } },
  );
  assert.deepEqual(writesFail.responses.map((response) => response.status), [200, 200]);
  assert.deepEqual(writesFail.stored.map((entry) => entry.number), ["+12122340152"]);

  // KV keeps no counts, so a count alone writes nothing there.
  const kv = createMockKV();
  assert.deepEqual(await markerOps({ RATE_LIMIT: kv }, { count: ["stored"], get: ["x"] }), { x: null });
  assert.equal(kv._store.size, 0);
});

/** Lets pending promises run until `check` holds. */
async function until(check) {
  for (let turn = 0; turn < 1000 && !check(); turn++) await new Promise((resolve) => setImmediate(resolve));
  assert.ok(check(), "the condition never held");
}

test("a copy that arrives while GitHub stores the first waits, and the first gets its markers under waitUntil", async () => {
  // 2026-11-25: twice a phone hung up mid-store (Cloudflare logged a client
  // disconnect), the Worker was cancelled after GitHub took the report, and the
  // app's resend was stored again. Before that, OkHttp's retry on another route
  // reached the Worker two to five seconds in, while the first was still storing.
  const originalFetch = globalThis.fetch;
  const originalError = console.error;
  const store = markerNamespace();
  const env = {
    RATE_LIMIT: createMockKV(),
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
    REPORT_MARKERS: store.namespace,
  };
  const id = "8f4a5b6c-7d8e-4f9a-8b1c-2d3e4f5a6b7c";
  let commits = 0;
  let finishFirst;
  globalThis.fetch = () => {
    commits += 1;
    const answer = new Response("{}", { status: 201 });
    if (commits > 1) return Promise.resolve(answer);
    return new Promise((resolve) => {
      finishFirst = () => resolve(answer);
    });
  };
  console.error = () => {};
  const held = [];
  const ctx = { waitUntil: (promise) => held.push(promise) };
  const send = (ip) =>
    worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": ip },
        body: JSON.stringify({ number: "+12122340161", type: "spam", report_id: id }),
      }),
      env,
      ctx,
    );
  try {
    const first = send("2001:db8:5:1::a");
    await until(() => commits === 1);
    assert.equal(held.length, 1, "the store runs under waitUntil");
    let released = false;
    held[0].then(() => {
      released = true;
    });

    const copy = await send("198.51.100.61");
    assert.equal(copy.status, 429);
    assert.equal((await copy.json()).already_stored, undefined, "not stored yet, so the app keeps it to send again");
    assert.equal(copy.headers.get("Retry-After"), "60");
    assert.equal(commits, 1, "the copy never reaches GitHub");
    assert.equal(released, false, "the request is held open while GitHub writes");

    finishFirst();
    assert.equal((await first).status, 200);
    await held[0];
    assert.equal(store.rows("markers").find((row) => row.key === `dedup:report:${id}`).value, "1");

    const resend = await send("203.0.113.61");
    assert.equal(resend.status, 429);
    assert.equal((await resend.json()).already_stored, true);
    assert.equal(commits, 1);
    assert.deepEqual(store.rows("daily_counts").map((row) => [row.kind, row.count]), [
      ["duplicate", 2],
      ["stored", 1],
    ]);
  } finally {
    globalThis.fetch = originalFetch;
    console.error = originalError;
  }
});

test("a report id's claim is let go when the report isn't stored, so the app's retry goes through at once", async () => {
  const report = { number: "+12122340162", type: "spam", report_id: "9a5b6c7d-8e9f-4a0b-9c2d-3e4f5a6b7c8d" };
  let calls = 0;
  const refused = await postReports(
    [
      { ip: "203.0.113.162", body: report },
      { ip: "203.0.113.162", body: report },
    ],
    () => (calls++ === 0 ? 500 : 201),
    { markers: true },
  );
  assert.deepEqual(refused.responses.map((response) => response.status), [500, 200]);
  assert.equal(refused.stored.length, 1);
  assert.deepEqual(refused.store.rows("markers").filter((row) => row.value === "pending"), []);

  // The Worker-wide budget filling after the peek, once the id is claimed.
  const counter = new ReportGlobalCounter();
  const fetchCounter = counter.fetch.bind(counter);
  let filled = false;
  counter.fetch = async (request) => {
    if (new URL(request.url).pathname === "/take" && !filled) {
      filled = true;
      for (let i = 0; i < 30; i++) await fetchCounter(new Request("https://global-counter/take"));
    }
    return fetchCounter(request);
  };
  const full = await postReports([{ ip: "203.0.113.163", body: { ...report, report_id: randomUUID() } }], () => 201, {
    markers: true,
    env: { REPORT_GLOBAL_COUNTER: counterNamespace(counter) },
  });
  assert.equal(full.responses[0].status, 429);
  assert.equal(full.stored.length, 0);
  assert.deepEqual(full.store.rows("markers").filter((row) => row.value === "pending"), []);
});

/**
 * GitHub's contents API for data/reports: one file per path, a PUT to a path
 * that's there needs its sha (422 without one), and a read says whether it's there.
 */
function reportFiles() {
  const files = new Map();
  return {
    files,
    answer(url, options = {}) {
      const path = new URL(url).pathname;
      if (options.method === "PUT") {
        if (files.has(path)) {
          return new Response(JSON.stringify({ message: 'Invalid request.\n\n"sha" wasn\'t supplied.' }), { status: 422 });
        }
        files.set(path, JSON.parse(options.body).content);
        return new Response("{}", { status: 201 });
      }
      return new Response(null, { status: files.has(path) ? 200 : 404 });
    },
  };
}

/** Sends one report per entry of `sends` ({ ip, at, body }) through `fetchStub`, on a clock that starts at `sends[0].at`. */
async function sendReports(sends, fetchStub) {
  const originalFetch = globalThis.fetch;
  const originalError = console.error;
  const store = markerNamespace();
  const env = {
    RATE_LIMIT: createMockKV(),
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
    REPORT_MARKERS: store.namespace,
  };
  globalThis.fetch = fetchStub;
  console.error = () => {};
  mock.timers.enable({ apis: ["Date"], now: sends[0].at });
  try {
    const responses = [];
    for (const { ip, at, body } of sends) {
      mock.timers.setTime(at);
      const response = await worker.fetch(
        new Request("https://reports.example", {
          method: "POST",
          headers: { "content-type": "application/json", "cf-connecting-ip": ip },
          body: JSON.stringify(body),
        }),
        env,
      );
      responses.push({ status: response.status, body: await response.json() });
    }
    return { responses, store };
  } finally {
    mock.timers.reset();
    globalThis.fetch = originalFetch;
    console.error = originalError;
  }
}

test("a report GitHub took without the Worker hearing back isn't stored again when the app resends it", async () => {
  // 2026-12-02: one report id landed in two files 119 s apart. GitHub had the
  // first copy, the Worker never got its answer, so no marker was written, the
  // claim lapsed after two minutes and the app's next try was stored again.
  const id = "0b6c7d8e-9f0a-4b1c-8d3e-4f5a6b7c8d9e";
  const body = { number: "+12122340171", type: "spam", report_id: id };
  const github = reportFiles();
  let lose = true;
  const start = Date.UTC(2026, 11, 2, 0, 12, 5);
  const { responses, store } = await sendReports(
    [
      { ip: "203.0.113.171", at: start, body },
      { ip: "198.51.100.171", at: start + 60_000, body },
      { ip: "192.0.2.171", at: start + 121_000, body },
      { ip: "203.0.113.172", at: start + 180_000, body },
    ],
    async (url, options) => {
      const answer = github.answer(url, options);
      if (lose && options.method === "PUT") {
        lose = false;
        throw new TypeError("Network connection lost.");
      }
      return answer;
    },
  );

  assert.deepEqual(responses.map((response) => response.status), [500, 429, 200, 429]);
  assert.equal(responses[1].body.already_stored, undefined, "the claim still stands, so the app keeps the report");
  assert.equal(responses[3].body.already_stored, true);
  assert.deepEqual([...github.files.keys()], [`/repos/SysAdminDoc/CallShield/contents/data/reports/r_${id}.json`]);
  const [kept] = github.files.values();
  assert.equal((await openSealed(kept)).report.report_id, id);
  assert.equal(store.rows("markers").find((row) => row.key === `dedup:report:${id}`).value, "1");
  assert.deepEqual(store.rows("daily_counts").map((row) => [row.kind, row.count]), [
    ["duplicate", 2],
    ["failed", 1],
    ["stored", 1],
  ]);
});

test("a report that met another commit gets one more try", async () => {
  const github = reportFiles();
  const at = Date.UTC(2026, 11, 12, 20, 0, 0);
  let puts = 0;
  const { responses, store } = await sendReports(
    [
      { ip: "203.0.113.177", at, body: { number: "+12122340174", type: "spam", report_id: randomUUID() } },
      { ip: "203.0.113.178", at, body: { number: "+12122340175", type: "spam" } },
    ],
    async (url, options) => {
      // Every first try loses to another commit, with an id or without one.
      if (options.method === "PUT" && puts++ % 2 === 0) return new Response('{"message":"Conflict"}', { status: 409 });
      return github.answer(url, options);
    },
  );
  assert.deepEqual(responses.map((response) => response.status), [200, 200]);
  assert.equal(puts, 4);
  assert.equal(github.files.size, 2);
  assert.deepEqual(store.rows("daily_counts").map((row) => [row.kind, row.count]), [["stored", 2]]);
});

test("a report GitHub stored behind an error answer is found on the resend, and a 422 or 409 with no file there stays a failure", async () => {
  const id = "1c7d8e9f-0a1b-4c2d-9e4f-5a6b7c8d9e0f";
  const body = { number: "+12122340172", type: "spam", report_id: id };
  const github = reportFiles();
  let puts = 0;
  const at = Date.UTC(2026, 11, 12, 20, 0, 0);
  const behindAnError = await sendReports(
    [
      { ip: "203.0.113.173", at, body },
      { ip: "203.0.113.173", at: at + 5_000, body },
    ],
    async (url, options) => {
      const answer = github.answer(url, options);
      if (options.method === "PUT" && puts++ === 0) return new Response('{"message":"Server Error"}', { status: 502 });
      return answer;
    },
  );
  assert.deepEqual(behindAnError.responses.map((response) => response.status), [500, 200]);
  assert.equal(github.files.size, 1);
  assert.deepEqual(behindAnError.store.rows("daily_counts").map((row) => [row.kind, row.count]), [
    ["failed", 1],
    ["stored", 1],
  ]);

  // GitHub refuses the content itself, or the write met another commit: with
  // no file there nothing is stored, so nothing is marked.
  for (const status of [422, 409]) {
    const refused = await sendReports(
      [{ ip: "203.0.113.174", at, body: { ...body, report_id: randomUUID() } }],
      async (_url, options) =>
        options.method === "PUT" ? new Response('{"message":"Refused"}', { status }) : new Response(null, { status: 404 }),
    );
    assert.equal(refused.responses[0].status, 500);
    assert.deepEqual(refused.store.rows("markers"), []);
    assert.deepEqual(refused.store.rows("daily_counts").map((row) => [row.kind, row.count]), [["failed", 1]]);
  }

  // A 409 on a path that's there is the same lost answer as the 422.
  const conflicted = await sendReports(
    [{ ip: "203.0.113.176", at, body: { ...body, report_id: randomUUID() } }],
    async (_url, options) =>
      options.method === "PUT" ? new Response('{"message":"Conflict"}', { status: 409 }) : new Response(null, { status: 200 }),
  );
  assert.equal(conflicted.responses[0].status, 200);
  assert.deepEqual(conflicted.store.rows("daily_counts").map((row) => [row.kind, row.count]), [["stored", 1]]);
});

test("a report with no id keeps a file name of its own for every store", async () => {
  // Older app versions send no id, so nothing ties a resend to the first copy.
  const github = reportFiles();
  const at = Date.UTC(2026, 11, 12, 20, 0, 0);
  const { responses } = await sendReports(
    [
      { ip: "203.0.113.175", at, body: { number: "+12122340173", type: "spam" } },
      { ip: "198.51.100.175", at: at + 1_000, body: { number: "+12122340173", type: "spam" } },
    ],
    async (url, options) => github.answer(url, options),
  );
  assert.deepEqual(responses.map((response) => response.status), [200, 200]);
  assert.equal(github.files.size, 2);
  for (const path of github.files.keys()) assert.match(path, /\/data\/reports\/r_\d{13}_[0-9a-f]{8}\.json$/);
});

// ── Sealed reports ────────────────────────────────────────────────────

/** A Worker environment that can store reports, with the test seal key. */
function sealedEnv(extra = {}) {
  return {
    RATE_LIMIT: createMockKV(),
    GITHUB_TOKEN: "test-token",
    REPORTER_BUCKET_SECRET: "s".repeat(32),
    REPORT_SEAL_PUBLIC_KEY: SEAL_PUBLIC_KEY,
    ...extra,
  };
}

/** POSTs one report; returns the answer and every call the Worker made to GitHub ({ url, method, body }). */
async function postOne(body, env, ip = "203.0.113.150") {
  const originalFetch = globalThis.fetch;
  const originalError = console.error;
  const calls = [];
  globalThis.fetch = async (url, options = {}) => {
    calls.push({ url: String(url), method: options.method, body: options.body ? JSON.parse(options.body) : null });
    return new Response("{}", { status: 201 });
  };
  console.error = () => {};
  try {
    const response = await worker.fetch(
      new Request("https://reports.example", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": ip },
        body: JSON.stringify(body),
      }),
      env,
    );
    return { response, calls };
  } finally {
    globalThis.fetch = originalFetch;
    console.error = originalError;
  }
}

test("a stored report is sealed, and opens back to the JSON the Worker built", async () => {
  const id = "4d5e6f7a-8b9c-4d0e-9f1a-2b3c4d5e6f7a";
  const { response, calls } = await postOne(
    {
      number: "+1 212 234 0181",
      type: "sms_spam",
      report_id: id,
      sms_domains: ["bad.example"],
      sms_url_indicators: ["shortener"],
      sms_body: "never stored",
    },
    sealedEnv(),
  );

  assert.equal(response.status, 200);
  assert.equal(calls.length, 1);
  const { envelope, report, text } = await openSealed(calls[0].body.content);
  assert.deepEqual(Object.keys(envelope).sort(), ["alg", "data", "iv", "key_id", "reported_at", "sealed", "wrapped_key"]);
  assert.equal(envelope.alg, "RSA-OAEP-256+A256GCM");
  assert.equal(envelope.key_id, SEAL_KEY_ID);
  assert.equal(Buffer.from(envelope.iv, "base64").length, 12);
  assert.equal(Buffer.from(envelope.wrapped_key, "base64").length, 384, "an AES key wrapped under a 3072-bit RSA key");
  // The report inside is the one the Worker has always stored, byte for byte.
  assert.deepEqual(Object.keys(report), [
    "number",
    "type",
    "reported_at",
    "source",
    "reporter_bucket",
    "reporter_device",
    "report_id",
    "sms_domains",
    "sms_url_indicators",
  ]);
  assert.equal(report.number, "+12122340181");
  assert.equal(report.type, "sms_spam");
  assert.equal(report.source, "community_app");
  assert.equal(report.report_id, id);
  assert.match(report.reporter_bucket, /^[a-f0-9]{16}$/);
  assert.match(report.reporter_device, /^[a-f0-9]{16}$/);
  assert.deepEqual(report.sms_domains, ["bad.example"]);
  assert.deepEqual(report.sms_url_indicators, ["shortener"]);
  assert.equal(text, JSON.stringify(report, null, 2));
  // The weekly liveness check ages the queue without the key.
  assert.equal(envelope.reported_at, report.reported_at);
});

test("no stored path, commit message or clear field carries the reported number", async () => {
  const sends = [
    { number: "+12122340191", type: "spam", report_id: "5e6f7a8b-9c0d-4e1f-8a2b-3c4d5e6f7a8b" },
    { number: "+442079460018", type: "scam" },
    { number: "+86 150 1794 4158", type: "robocall", report_id: "6f7a8b9c-0d1e-4f2a-9b3c-4d5e6f7a8b9c" },
    // The id's first eight characters, which the commit message carries, are digits of the number.
    { number: "+12345678901", type: "spam", report_id: "12345678-9012-4abc-8def-0123456789ab" },
    { number: "+12345678901", type: "not_spam" },
  ];
  const seals = [];
  for (const [index, body] of sends.entries()) {
    const { response, calls } = await postOne(body, sealedEnv(), `198.51.100.${200 + index}`);
    assert.equal(response.status, 200, body.number);
    assert.equal(calls.length, 1, body.number);
    const [{ url, method, body: put }] = calls;
    const { envelope, report } = await openSealed(put.content);
    const digits = report.number.slice(1);
    assert.equal(digits, normalizePhoneNumberForReport(body.number).slice(1));
    const subscriber = digits.slice(-8);

    assert.equal(method, "PUT");
    const path = new URL(url).pathname;
    if (body.report_id) {
      assert.equal(path, `/repos/SysAdminDoc/CallShield/contents/data/reports/r_${body.report_id}.json`);
      assert.equal(put.message, `Community report ${body.report_id.slice(0, 8)}`);
    } else {
      assert.match(path, /\/data\/reports\/r_\d{13}_[0-9a-f]{8}\.json$/);
      assert.equal(put.message, "Community report");
    }
    const clear = { ...envelope };
    delete clear.data;
    delete clear.wrapped_key;
    delete clear.iv;
    for (const [what, value] of [["path", path], ["commit message", put.message], ["clear fields", JSON.stringify(clear)]]) {
      assert.equal(value.includes(digits), false, `${what} names ${report.number}`);
      assert.equal(value.includes(subscriber), false, `${what} carries the end of ${report.number}`);
    }
    assert.equal(atob(put.content).includes(digits), false, `the stored file names ${report.number}`);
    seals.push(envelope);
  }
  // A fresh key and IV for every report.
  assert.equal(new Set(seals.map((envelope) => envelope.iv)).size, seals.length);
  assert.equal(new Set(seals.map((envelope) => envelope.wrapped_key)).size, seals.length);
});

test("without a seal key it can read, the Worker stores nothing and answers 503", async () => {
  const spki = async (key) => Buffer.from(await subtle.exportKey("spki", key)).toString("base64");
  const ec = await subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const small = await subtle.generateKey(
    { name: "RSA-OAEP", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["encrypt", "decrypt"],
  );
  const broken = {
    missing: undefined,
    empty: "",
    "not base64": "not a key at all!",
    truncated: SEAL_PUBLIC_KEY.slice(0, 120),
    "an EC key": await spki(ec.publicKey),
    "a 2048-bit key": await spki(small.publicKey),
  };
  for (const [what, value] of Object.entries(broken)) {
    const kv = createMockKV();
    const env = sealedEnv({ RATE_LIMIT: kv });
    if (value === undefined) delete env.REPORT_SEAL_PUBLIC_KEY;
    else env.REPORT_SEAL_PUBLIC_KEY = value;
    const { response, calls } = await postOne({ number: "+12122340201", type: "spam", report_id: randomUUID() }, env);
    assert.equal(response.status, 503, what);
    assert.equal(response.headers.get("retry-after"), "300", what);
    assert.deepEqual(calls, [], `${what}: nothing reaches GitHub`);
    assert.equal(kv._store.size, 0, `${what}: no budget, claim or marker is spent`);
  }
  // The same Worker stores once the key is there.
  const { response } = await postOne({ number: "+12122340201", type: "spam", report_id: randomUUID() }, sealedEnv());
  assert.equal(response.status, 200);
});
