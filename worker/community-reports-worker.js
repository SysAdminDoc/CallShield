const FORMAT_CONTROL_CODES = new Set([0x200B, 0x200C, 0x200D, 0x200E, 0x200F, 0xFEFF]);
const MAX_SMS_DOMAINS = 10;
const MAX_SMS_URL_INDICATORS = 10;
const DOMAIN_RE = /^[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?$/;
const URL_INDICATOR_RE = /^[a-z_]{3,40}$/;
const MIN_REPORTER_SECRET_LENGTH = 32;

// Every assigned one/two-digit ITU-T E.164 country calling code. Calling codes
// are prefix-free by design, so "1 or 7 -> one digit, else in this set -> two
// digits, else three digits" splits any E.164 string exactly.
const ONE_DIGIT_COUNTRY_CODES = new Set(["1", "7"]);
const TWO_DIGIT_COUNTRY_CODES = new Set([
  "20", "27",
  "30", "31", "32", "33", "34", "36", "39",
  "40", "41", "43", "44", "45", "46", "47", "48", "49",
  "51", "52", "53", "54", "55", "56", "57", "58",
  "60", "61", "62", "63", "64", "65", "66",
  "81", "82", "84", "86",
  "90", "91", "92", "93", "94", "95", "98",
]);

// Countries whose national significant numbers genuinely retain a leading 0 in
// E.164 - stripping it there would corrupt the number, not repair it:
//   +39  Italy (and Vatican City, which E.164-splits under 39): +39 06 ... is
//        correct E.164 for Rome.
//   +225 Cote d'Ivoire: the 2021 ARTCI renumbering moved to 10-digit national
//        numbers that begin with 0 (01/05/07 mobile, 21/25/27 fixed).
// Everywhere else a 0 straight after the country code is a national trunk
// prefix that does not belong in E.164.
const TRUNK_ZERO_SIGNIFICANT_COUNTRY_CODES = new Set(["39", "225"]);

/** Split an E.164 digit string into [countryCode, nationalNumber], or null. */
function splitCountryCode(digits) {
  if (!digits) return null;
  if (ONE_DIGIT_COUNTRY_CODES.has(digits.slice(0, 1))) return [digits.slice(0, 1), digits.slice(1)];
  if (TWO_DIGIT_COUNTRY_CODES.has(digits.slice(0, 2))) return [digits.slice(0, 2), digits.slice(2)];
  if (digits.length >= 3) return [digits.slice(0, 3), digits.slice(3)];
  return null;
}

/**
 * Drop the national trunk prefix a human transcribed into an international
 * number, e.g. "+86 0558 646 8536" (Fuyang, China) -> "+86 558 646 8536".
 *
 * The app canonicalizes incoming calls with PhoneNumberUtils.formatNumberToE164,
 * which never emits the trunk digit, so an un-stripped row is dead weight: it
 * can never match a real call. Mirrors strip_national_trunk_prefix in
 * scripts/phone_normalization.py and CommunityContributor.stripNationalTrunkPrefix
 * in the app - scripts/normalizer_fixtures.json gates all three against drift.
 */
export function stripNationalTrunkPrefix(digits) {
  const split = splitCountryCode(digits);
  if (split === null) return digits;
  const [countryCode, national] = split;
  if (TRUNK_ZERO_SIGNIFICANT_COUNTRY_CODES.has(countryCode)) return digits;
  const stripped = national.replace(/^0+/, "");
  // All-zero national part: leave the input alone and let validation reject it.
  if (stripped === "") return digits;
  return countryCode + stripped;
}

export function normalizePhoneNumberForReport(number) {
  if (typeof number !== "string") return null;

  let cleaned = "";
  for (const ch of number) {
    if (!FORMAT_CONTROL_CODES.has(ch.charCodeAt(0))) cleaned += ch;
  }
  cleaned = cleaned.trim();

  // An explicit "+" means the digits already start with a country calling
  // code. The bare-10-digit -> NANP heuristic must never apply then: many
  // countries total exactly 10 digits with their code (+45 Denmark, +47
  // Norway, 8-digit +32/+43 numbers...), and prefixing "1" would fabricate a
  // valid-looking US number owned by an unrelated subscriber. Mirrors
  // scripts/phone_normalization.py normalize_report_number.
  const explicitInternational = cleaned.startsWith("+");

  let digits = "";
  for (const ch of cleaned) {
    if (ch >= "0" && ch <= "9") digits += ch;
  }

  if (digits.length < 7 || digits.length > 15) return null;
  // Without a "+" only ten digits say where a number belongs. Any other bare
  // length is a guess that can land on a real subscriber: a Chinese mobile
  // sent as 15017944158 became +1 501-794-4158, an Arkansas line.
  if (!explicitInternational) return digits.length === 10 ? `+1${digits}` : null;
  // Only an explicitly international number tells us where the country code
  // ends, which is what trunk-prefix stripping needs.
  digits = stripNationalTrunkPrefix(digits);
  if (digits.length < 7 || digits.length > 15) return null;
  return `+${digits}`;
}

/**
 * Reject fictional, malformed, and structurally invalid report numbers before
 * they are committed to the shared database. Mirrors is_plausible_number in
 * scripts/phone_normalization.py. Expects the E.164 output of
 * normalizePhoneNumberForReport ("+digits").
 */
export function isPlausibleReportNumber(e164) {
  if (typeof e164 !== "string" || !e164.startsWith("+")) return false;
  const digits = e164.slice(1);
  if (!/^[0-9]+$/.test(digits)) return false;
  if (digits.length < 8 || digits.length > 15) return false;
  if (digits[0] === "0") return false; // no country calling code starts with 0
  if (digits[0] === "1") {
    // NANP
    if (digits.length !== 11) return false;
    const npa = digits.slice(1, 4);
    const nxx = digits.slice(4, 7);
    // Area code: N[0-9][0-9]; not an N11 service code, not the 555 pseudo-code.
    if (npa[0] < "2" || npa.slice(1) === "11" || npa === "555") return false;
    // Exchange: N[0-9][0-9]; 555 is reserved for fiction/directory assistance.
    if (nxx[0] < "2" || nxx === "555") return false;
  }
  return true;
}

export function normalizeSmsDomain(value) {
  if (typeof value !== "string") return null;

  let domain = value.toLowerCase().trim();
  domain = domain.replace(/^https?:\/\//, "").replace(/^www\./, "");
  domain = domain.split("/")[0].split("?")[0].split("#")[0].split(":")[0];
  domain = domain.replace(/^\.+|\.+$/g, "");
  if (domain.length < 5 || domain.length > 253) return null;
  if (!domain.includes(".")) return null;
  if (!DOMAIN_RE.test(domain)) return null;

  const labels = domain.split(".");
  if (labels.some((label) => label.length < 1 || label.length > 63)) return null;
  if (labels.some((label) => label.startsWith("-") || label.endsWith("-"))) return null;
  return domain;
}

export function sanitizeSmsDomains(value) {
  if (!Array.isArray(value)) return [];

  const domains = [];
  for (const raw of value) {
    const domain = normalizeSmsDomain(raw);
    if (domain && !domains.includes(domain)) domains.push(domain);
    if (domains.length >= MAX_SMS_DOMAINS) break;
  }
  return domains;
}

export function sanitizeSmsUrlIndicators(value) {
  if (!Array.isArray(value)) return [];

  const indicators = [];
  for (const raw of value) {
    if (typeof raw !== "string") continue;
    const indicator = raw.toLowerCase().trim();
    if (URL_INDICATOR_RE.test(indicator) && !indicators.includes(indicator)) {
      indicators.push(indicator);
    }
    if (indicators.length >= MAX_SMS_URL_INDICATORS) break;
  }
  return indicators;
}

export function sanitizeSmsReportFields(body) {
  return {
    sms_domains: sanitizeSmsDomains(body?.sms_domains),
    sms_url_indicators: sanitizeSmsUrlIndicators(body?.sms_url_indicators),
  };
}

// ── Rate-limit constants ──────────────────────────────────────────────
// Per-IP burst window: at most RATE_LIMIT_MAX_REQUESTS reports within
// RATE_LIMIT_WINDOW_S seconds. The KV key stores a JSON counter with an
// expiration TTL equal to the window so stale keys self-clean.
const RATE_LIMIT_WINDOW_S = 60;
const RATE_LIMIT_MAX_REQUESTS = 5;
// A carrier hands each phone its own /64 out of a shared /48, so the /48 (an
// IPv4 /24) gets a larger budget than one client, and the whole Worker gets one
// per minute so a flood spread over many networks can't turn into a flood of
// GitHub commits.
const GROUP_RATE_LIMIT_MAX_REQUESTS = 20;
// The Durable Object free tier is 100,000 calls and 100,000 written rows a day,
// and past it the objects don't start until midnight UTC. A stored report makes
// 5 calls and writes 6 rows, 2 of them when its markers are swept, so 10 a
// minute all day is 72,000 calls and 86,400 rows. The rest is for repeats.
const GLOBAL_RATE_LIMIT_MAX_REQUESTS = 10;
// GitHub's primary limit resets within the hour.
const GITHUB_DEFAULT_RETRY_AFTER_S = 60;
const GITHUB_MAX_RETRY_AFTER_S = 3600;

// Reports are a phone number, a type and a few redacted SMS indicators.
const MAX_BODY_BYTES = 10000;

// Per-number dedup: one client reports a number once a UTC day per vote (spam
// or not spam). That is how the merge counts it, one reporter for one number
// on one day, so a second report that day would be folded away there and is
// not stored here. The marker lasts until the next UTC midnight and never less
// than this window, so a replay that straddles midnight still waits.
const DEDUP_WINDOW_S = 300;

// The app gives each report an id and keeps it for every attempt. Its
// outbox retries for about two days at most, so a week covers every resend,
// including one from another network that the /64 dedup can't see.
const REPORT_ID_DEDUP_S = 7 * 24 * 60 * 60;
const REPORT_ID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

// An IPv6 subscriber is handed at least a /64, and often a /56 or /48, so
// keying on the full address let one line act as endless distinct clients.
// The limiter and dedup key on the /64. Each report carries two reporter
// buckets for the hot list: the /48 group and the /64 device. Mobile carriers
// give each device its own /64 out of a shared /48, so the hot list counts
// devices, but at most two per group, because a /56 or /48 holder could
// otherwise mint 256 to 65,536 "reporters".
const LIMITER_PREFIX_BITS = 64;
const REPORTER_PREFIX_BITS = 48;
const REPORTER_DEVICE_PREFIX_BITS = 64;

function allowsUnlimitedReports(env) {
  return env?.ALLOW_UNLIMITED_REPORTS === "true";
}

function hasClientIp(ip) {
  return typeof ip === "string" && ip.trim().length > 0 && ip.trim().length <= 128;
}

/** Eight zero-padded hex groups, or null when the text isn't an IPv6 address. */
function expandIpv6(address) {
  let text = address.toLowerCase();
  const dotted = text.match(/^(.*:)(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if (dotted) {
    const octets = dotted.slice(2).map(Number);
    if (octets.some((octet) => octet > 255)) return null;
    text =
      dotted[1] +
      ((octets[0] << 8) | octets[1]).toString(16) +
      ":" +
      ((octets[2] << 8) | octets[3]).toString(16);
  }
  const halves = text.split("::");
  if (halves.length > 2) return null;
  const head = halves[0] ? halves[0].split(":") : [];
  const tail = halves.length === 2 && halves[1] ? halves[1].split(":") : [];
  const missing = 8 - head.length - tail.length;
  if (halves.length === 2 ? missing < 1 : missing !== 0) return null;
  const groups = [...head, ...Array(halves.length === 2 ? missing : 0).fill("0"), ...tail];
  if (groups.some((group) => !/^[0-9a-f]{1,4}$/.test(group))) return null;
  return groups.map((group) => group.padStart(4, "0"));
}

/**
 * The identity an abuse control keys on: an IPv4 address as it is, an IPv6
 * address cut to its first `prefixBits` (a multiple of 16). An IPv4 address
 * written in IPv6-mapped form counts as the IPv4 address.
 */
export function clientKey(ip, prefixBits) {
  const address = ip.trim();
  if (!address.includes(":")) return address;
  const groups = expandIpv6(address);
  if (!groups) return address;
  if (groups.slice(0, 5).every((group) => group === "0000") && groups[5] === "ffff") {
    const [high, low] = [parseInt(groups[6], 16), parseInt(groups[7], 16)];
    return [high >> 8, high & 255, low >> 8, low & 255].join(".");
  }
  return `${groups.slice(0, prefixBits / 16).join(":")}::/${prefixBits}`;
}

/** Return the Cloudflare-provided client identity without a shared fallback. */
export function getClientIp(request) {
  const ip = request?.headers?.get("cf-connecting-ip")?.trim();
  return hasClientIp(ip) ? ip : null;
}

/** Validate the bindings required to accept a state-changing report. */
export function validateReportEnvironment(env) {
  const missing = [];
  if (!env?.RATE_LIMIT && !allowsUnlimitedReports(env)) missing.push("RATE_LIMIT");
  if (typeof env?.GITHUB_TOKEN !== "string" || env.GITHUB_TOKEN.length === 0) {
    missing.push("GITHUB_TOKEN");
  }
  if (
    typeof env?.REPORTER_BUCKET_SECRET !== "string" ||
    env.REPORTER_BUCKET_SECRET.length < MIN_REPORTER_SECRET_LENGTH
  ) {
    missing.push("REPORTER_BUCKET_SECRET");
  }
  if (typeof env?.REPORT_SEAL_PUBLIC_KEY !== "string" || env.REPORT_SEAL_PUBLIC_KEY.trim().length === 0) {
    missing.push("REPORT_SEAL_PUBLIC_KEY");
  }
  return { ready: missing.length === 0, missing };
}

// ── Sealed reports ────────────────────────────────────────────────────
// The repository is public and anyone can report any number, so a report is
// sealed before it's committed: the report JSON is encrypted with a fresh
// AES-256-GCM key and IV, and that key is wrapped with RSA-OAEP (SHA-256)
// under the maintainer's 3072-bit public key (REPORT_SEAL_PUBLIC_KEY, base64
// SPKI DER). Only the private key, kept off the repository, opens it.
// scripts/report_seal.py is the other half of this format.
export const SEAL_ALGORITHM = "RSA-OAEP-256+A256GCM";
const SEAL_MIN_MODULUS_BITS = 3072;
let sealKeyCache = { spki: "", seal: null };

function bytesToBase64(bytes) {
  const view = new Uint8Array(bytes);
  let binary = "";
  for (let offset = 0; offset < view.length; offset += 0x8000) {
    binary += String.fromCharCode(...view.subarray(offset, offset + 0x8000));
  }
  return btoa(binary);
}

function base64ToBytes(text) {
  const binary = atob(text);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
  return bytes;
}

/**
 * The seal key from REPORT_SEAL_PUBLIC_KEY: { key, keyId }, where keyId is the
 * first 16 hex digits of SHA-256 over the SPKI DER. Throws when the variable is
 * missing or isn't a 3072-bit (or larger) RSA public key, and the handler then
 * stores nothing.
 */
export async function reportSealKey(env) {
  const spki = typeof env?.REPORT_SEAL_PUBLIC_KEY === "string" ? env.REPORT_SEAL_PUBLIC_KEY.replace(/\s+/g, "") : "";
  if (!spki) throw new Error("REPORT_SEAL_PUBLIC_KEY is not set");
  if (sealKeyCache.spki === spki) return sealKeyCache.seal;
  const der = base64ToBytes(spki);
  const key = await crypto.subtle.importKey("spki", der, { name: "RSA-OAEP", hash: "SHA-256" }, false, ["encrypt"]);
  if (!(key.algorithm?.modulusLength >= SEAL_MIN_MODULUS_BITS)) {
    throw new Error(`REPORT_SEAL_PUBLIC_KEY is a ${key.algorithm?.modulusLength}-bit key, under ${SEAL_MIN_MODULUS_BITS}`);
  }
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", der));
  const keyId = Array.from(digest.slice(0, 8), (byte) => byte.toString(16).padStart(2, "0")).join("");
  const seal = { key, keyId };
  sealKeyCache = { spki, seal };
  return seal;
}

/**
 * Seal a report's stored text. Only `reported_at` stays in the clear, because
 * the weekly liveness check ages the queue by it without the private key.
 */
export async function sealReport(content, reportedAt, seal) {
  const rawKey = crypto.getRandomValues(new Uint8Array(32));
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const aesKey = await crypto.subtle.importKey("raw", rawKey, { name: "AES-GCM" }, false, ["encrypt"]);
  const data = await crypto.subtle.encrypt({ name: "AES-GCM", iv }, aesKey, new TextEncoder().encode(content));
  const wrappedKey = await crypto.subtle.encrypt({ name: "RSA-OAEP" }, seal.key, rawKey);
  return {
    sealed: 1,
    alg: SEAL_ALGORITHM,
    key_id: seal.keyId,
    reported_at: reportedAt,
    wrapped_key: bytesToBase64(wrappedKey),
    iv: bytesToBase64(iv),
    data: bytesToBase64(data),
  };
}

/**
 * A number as a log line may show it: the first three digits and the last
 * two. A `wrangler tail` reader can tell a held number's floods apart without
 * the log naming anyone's number.
 */
export function maskReportNumber(e164) {
  const digits = typeof e164 === "string" ? e164.replace(/\D/g, "") : "";
  if (digits.length < 8) return "+***";
  return `+${digits.slice(0, 3)}${"*".repeat(digits.length - 5)}${digits.slice(-2)}`;
}

/**
 * Produce a daily-rotating, non-reversible reporter bucket. The public report
 * queue can count independent sources without storing an IP address or a
 * stable cross-day identity. An IPv6 reporter is bucketed by its /48; an IPv4
 * bucket is the same one this function has always produced.
 */
export async function deriveReporterBucket(ip, reportedAt, secret) {
  return hmacBucket(`v1:${reportDay(reportedAt)}:${clientKey(ip, REPORTER_PREFIX_BITS)}`, secret);
}

/**
 * The device bucket stored beside the group bucket: the same daily HMAC over
 * the reporter's /64, under its own label so it never equals a group bucket.
 * An IPv4 reporter has one device per address.
 */
export async function deriveReporterDevice(ip, reportedAt, secret) {
  return hmacBucket(`device-v1:${reportDay(reportedAt)}:${clientKey(ip, REPORTER_DEVICE_PREFIX_BITS)}`, secret);
}

function reportDay(reportedAt) {
  return new Date(reportedAt).toISOString().slice(0, 10);
}

async function hmacBucket(message, secret) {
  if (typeof secret !== "string" || secret.length < MIN_REPORTER_SECRET_LENGTH) {
    throw new Error("REPORTER_BUCKET_SECRET is missing or too short");
  }
  const encoder = new TextEncoder();
  const key = await crypto.subtle.importKey(
    "raw",
    encoder.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const signature = await crypto.subtle.sign("HMAC", key, encoder.encode(message));
  return Array.from(new Uint8Array(signature).slice(0, 8), (byte) =>
    byte.toString(16).padStart(2, "0"),
  ).join("");
}

/**
 * Read a request body of at most `limit` bytes, or null when it is longer.
 * A chunked request carries no Content-Length, and request.text() would buffer
 * all of it before its size could be checked.
 */
export async function readBoundedText(request, limit = MAX_BODY_BYTES) {
  if (!request.body) return "";
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > limit) {
      await reader.cancel();
      return null;
    }
    chunks.push(value);
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder().decode(bytes);
}

/**
 * The network a client's group budget keys on: an IPv6 /48 (a carrier hands
 * each phone a /64 out of a shared /48) or an IPv4 /24, so a handful of
 * addresses in one block can't each spend a full client budget.
 */
export function limiterGroupKey(ip) {
  const key = clientKey(ip, REPORTER_PREFIX_BITS);
  const octets = key.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.\d{1,3}$/);
  return octets ? `${octets[1]}.${octets[2]}.${octets[3]}.0/24` : key;
}

/**
 * Check the per-client and per-group rate limits. Returns
 * { allowed: boolean, remaining: number, retryAfter: number } for the first
 * budget that refuses, or for the client budget when both allow.
 *
 * The Worker-wide budget is only peeked at here, and only when the
 * REPORT_GLOBAL_COUNTER Durable Object is bound, so a full Worker answers
 * without reading the markers. It comes last, because each peek is one of the
 * day's free object calls: a client over its own budget costs none.
 * takeWorkerBudget charges the shared budget once the report has passed
 * validation and the duplicate checks, so a malformed, invalid or repeated
 * report can't spend a slot everyone shares.
 *
 * When the REPORT_LIMITER rate-limiting binding is bound it is authoritative:
 * the platform evaluates its counter atomically per key, so a burst of
 * concurrent requests cannot slip past the cap the way it can between the KV
 * counter's read and write (KV is eventually consistent and non-atomic).
 * The KV counter remains as a best-effort fallback for a deployment that has
 * not provisioned the limiter binding yet.
 *
 * Missing bindings fail closed unless a local test explicitly sets
 * ALLOW_UNLIMITED_REPORTS=true. Production must never set that flag.
 */
export async function checkRateLimit(ip, env) {
  if (!hasClientIp(ip)) {
    return { allowed: false, remaining: 0, retryAfter: 0, identityError: true };
  }
  const client = clientKey(ip, LIMITER_PREFIX_BITS);
  const group = limiterGroupKey(ip);
  const budgets = [
    { limiter: env?.REPORT_LIMITER, key: client, kvKey: `rl:${client}`, max: RATE_LIMIT_MAX_REQUESTS },
    { limiter: env?.REPORT_GROUP_LIMITER, key: group, kvKey: `rlg:${group}`, max: GROUP_RATE_LIMIT_MAX_REQUESTS },
  ];
  let first;
  for (const budget of budgets) {
    const outcome = await consumeBudget(budget, env);
    if (!outcome.allowed) return outcome;
    first ??= outcome;
  }
  const counter = env?.REPORT_GLOBAL_COUNTER;
  if (counter) {
    const open = await askGlobalCounter(counter, "peek");
    if (!open.allowed) return open;
  }
  return first;
}

/**
 * Charge one report to the Worker-wide budget, right before it is stored.
 *
 * The budget is the REPORT_GLOBAL_COUNTER Durable Object when it is bound. A
 * rate-limiting binding counts separately in every Cloudflare location, so it
 * can't hold one budget for the whole Worker; the single object can. Without
 * the object, REPORT_GLOBAL_LIMITER or the KV counter hold it instead.
 */
export async function takeWorkerBudget(env) {
  const counter = env?.REPORT_GLOBAL_COUNTER;
  if (counter) return askGlobalCounter(counter, "take");
  return consumeBudget(
    { limiter: env?.REPORT_GLOBAL_LIMITER, key: "all", kvKey: "rlall", max: GLOBAL_RATE_LIMIT_MAX_REQUESTS },
    env,
  );
}

/**
 * Seconds to wait when GitHub refused a commit for a rate limit, or null when
 * it refused for another reason. GitHub answers its primary and secondary
 * limits with 403 or 429 and marks them with `retry-after`, a zero
 * `x-ratelimit-remaining`, or a message naming the limit. Any other 403 means
 * the token can't write the repository, which waiting won't fix.
 */
export function githubRetryAfter(response, body, now = Date.now()) {
  if (response.status !== 403 && response.status !== 429) return null;
  const retryAfter = Number(response.headers.get("retry-after"));
  if (Number.isFinite(retryAfter) && retryAfter > 0) {
    return Math.min(Math.ceil(retryAfter), GITHUB_MAX_RETRY_AFTER_S);
  }
  if (response.headers.get("x-ratelimit-remaining") === "0") {
    const reset = Number(response.headers.get("x-ratelimit-reset"));
    const wait = reset > 0 ? Math.ceil(reset - now / 1000) : GITHUB_DEFAULT_RETRY_AFTER_S;
    return Math.min(Math.max(wait, 1), GITHUB_MAX_RETRY_AFTER_S);
  }
  if (response.status === 429 || /rate limit/i.test(body)) return GITHUB_DEFAULT_RETRY_AFTER_S;
  return null;
}

/** The answer for a budget that refused: 503 when its state couldn't be read, else 429. */
function budgetRefusal(outcome, responseHeaders) {
  if (outcome.configurationError || outcome.stateError) {
    return new Response(JSON.stringify({ error: "Reporting service is temporarily unavailable" }), {
      status: 503,
      headers: { ...responseHeaders, "Retry-After": "300", "Content-Type": "application/json" },
    });
  }
  return new Response(JSON.stringify({ error: "Rate limited, please retry later" }), {
    status: 429,
    headers: {
      ...responseHeaders,
      "Content-Type": "application/json",
      "Retry-After": String(outcome.retryAfter),
    },
  });
}

/** Peek at or take from the Worker-wide budget held by the one counter object. */
async function askGlobalCounter(namespace, action) {
  let answer;
  try {
    const stub = namespace.get(namespace.idFromName(GLOBAL_COUNTER_NAME));
    const response = await stub.fetch(`https://global-counter/${action}`, { method: "POST" });
    answer = await response.json();
  } catch (error) {
    console.error("Unable to reach the Worker-wide report counter", error);
    return { allowed: false, remaining: 0, retryAfter: 0, stateError: true };
  }
  if (answer?.allowed === true) {
    return { allowed: true, remaining: answer.remaining, retryAfter: 0 };
  }
  if (answer?.allowed === false && Number.isFinite(answer.retryAfter)) {
    return { allowed: false, remaining: 0, retryAfter: Math.max(1, Math.ceil(answer.retryAfter)) };
  }
  console.error("Malformed answer from the Worker-wide report counter");
  return { allowed: false, remaining: 0, retryAfter: 0, stateError: true };
}

const GLOBAL_COUNTER_NAME = "all";

/**
 * The Worker-wide report budget, one instance (named "all") for every
 * Cloudflare location. Each request runs to completion without awaiting, so
 * the check and the increment can't interleave. The count lives in memory:
 * the object stays loaded while reports arrive, and one evicted after a quiet
 * spell starts a fresh window, which an idle minute would have given anyway.
 */
export class ReportGlobalCounter {
  constructor(_state, _env, now = () => Date.now()) {
    this.now = now;
    this.windowStart = 0;
    this.count = 0;
  }

  async fetch(request) {
    const action = new URL(request.url).pathname.slice(1);
    if (action !== "peek" && action !== "take") {
      return new Response("Not found", { status: 404 });
    }
    const now = this.now();
    if (now - this.windowStart >= RATE_LIMIT_WINDOW_S * 1000) {
      this.windowStart = now;
      this.count = 0;
    }
    const allowed = this.count < GLOBAL_RATE_LIMIT_MAX_REQUESTS;
    if (allowed && action === "take") this.count += 1;
    const retryAfter = allowed
      ? 0
      : Math.max(1, Math.ceil((this.windowStart + RATE_LIMIT_WINDOW_S * 1000 - now) / 1000));
    return new Response(
      JSON.stringify({ allowed, remaining: GLOBAL_RATE_LIMIT_MAX_REQUESTS - this.count, retryAfter }),
      { headers: { "Content-Type": "application/json" } },
    );
  }
}

// ── Report markers and daily counts ───────────────────────────────────
// The duplicate, report-id and ban markers, and a count per day of what
// happened to reports, live in one SQLite-backed Durable Object
// (REPORT_MARKERS, the instance named "markers"). Workers KV on the free plan
// takes 1,000 writes a day, and each stored report wrote two: 432 on
// 2026-11-24, up from 161 two weeks before. A refused write loses its marker
// while the report is still stored, so the day-long dedup and the ban would
// stop working without a sound. A SQLite object takes 100,000 row writes a
// day. Without the binding the markers stay in KV, as before, with no counts.
const MARKERS_NAME = "markers";
const DAY_MS = 24 * 60 * 60 * 1000;
const DAILY_COUNT_DAYS = 90;
// What happened to each report. "_app" counts the ones whose user agent is the
// app's (OkHttp's default), the share a ban would cost real people.
export const DAILY_COUNT_KINDS = ["stored", "duplicate", "held", "held_app", "banned", "banned_app", "failed"];
const MAX_MARKER_TTL_S = REPORT_ID_DEDUP_S;
// A report id's marker while its store runs. GitHub takes about 2 s (6 s at
// worst), so a claim older than two minutes belongs to a request that died.
const REPORT_CLAIM = "pending";
const REPORT_CLAIM_TTL_S = 120;
// How long a copy that arrived mid-store is asked to wait. By then the first
// copy is stored, and the retry is answered as already stored.
const IN_FLIGHT_RETRY_S = 60;
// Each report is a commit. Of two at the same moment GitHub takes one and
// answers 409 to the other, which goes in on its next try. The wait differs
// from report to report, so a second pair doesn't meet again.
const CONFLICT_RETRY_MS = 300;

function utcDay(epochMs) {
  return new Date(epochMs).toISOString().slice(0, 10);
}

/**
 * The marker store. Requests are POSTs to /ops with { get, put, count, claim,
 * release }: the puts are written, each release ({ key, value }) deletes its
 * key if it still holds that value, each count kind goes up by one for today
 * (UTC), the gets are read, and then each claim ({ key, value, ttl }) is
 * written only where its key holds no live value. Gets read before claims, so
 * a claimed key that reads null is now this request's. One round trip does a
 * report's whole check or record, and the object answers one request at a
 * time, so two requests can't both take a claim. GET /counts returns
 * { days: { "YYYY-MM-DD": { kind: n } } } for the last 90 days. An alarm after
 * each UTC midnight drops expired markers and old counts.
 */
export class ReportMarkers {
  constructor(state, _env, now = () => Date.now()) {
    this.storage = state.storage;
    this.sql = state.storage.sql;
    this.now = now;
    this.alarmSet = false;
    // WITHOUT ROWID keeps a write to one row, where a rowid table also writes its key's index.
    this.sql.exec(
      "CREATE TABLE IF NOT EXISTS markers (key TEXT PRIMARY KEY, value TEXT NOT NULL, expires_at INTEGER NOT NULL) WITHOUT ROWID",
    );
    this.sql.exec(
      "CREATE TABLE IF NOT EXISTS daily_counts (day TEXT NOT NULL, kind TEXT NOT NULL, count INTEGER NOT NULL, PRIMARY KEY (day, kind)) WITHOUT ROWID",
    );
  }

  async fetch(request) {
    const action = new URL(request.url).pathname.slice(1);
    const now = this.now();
    if (action === "counts" && request.method === "GET") {
      const since = utcDay(now - (DAILY_COUNT_DAYS - 1) * DAY_MS);
      const days = {};
      for (const row of this.sql.exec("SELECT day, kind, count FROM daily_counts WHERE day >= ? ORDER BY day, kind", since).toArray()) {
        (days[row.day] ??= {})[row.kind] = row.count;
      }
      return Response.json({ days });
    }
    if (action !== "ops" || request.method !== "POST") return new Response("Not found", { status: 404 });
    let ops;
    try {
      ops = await request.json();
    } catch (_error) {
      return new Response("Request body must be valid JSON", { status: 400 });
    }
    const list = (name) => (Array.isArray(ops?.[name]) ? ops[name] : []);
    const puts = list("put");
    const claims = list("claim");
    const releases = list("release");
    const counts = list("count");
    const gets = list("get");
    const isKey = (key) => typeof key === "string" && key.length <= 256;
    const isMarker = (put) =>
      isKey(put?.key) && typeof put.value === "string" && Number.isInteger(put.ttl) && put.ttl > 0 && put.ttl <= MAX_MARKER_TTL_S;
    const valid =
      puts.every(isMarker) &&
      claims.every(isMarker) &&
      releases.every((release) => isKey(release?.key) && typeof release.value === "string") &&
      counts.every((kind) => DAILY_COUNT_KINDS.includes(kind)) &&
      gets.every(isKey);
    if (!valid) return new Response("Malformed marker operations", { status: 400 });

    const seconds = Math.floor(now / 1000);
    for (const put of puts) {
      this.sql.exec(
        "INSERT INTO markers (key, value, expires_at) VALUES (?, ?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value, expires_at = excluded.expires_at",
        put.key,
        put.value,
        seconds + put.ttl,
      );
    }
    for (const release of releases) {
      this.sql.exec("DELETE FROM markers WHERE key = ? AND value = ?", release.key, release.value);
    }
    for (const kind of counts) {
      this.sql.exec(
        "INSERT INTO daily_counts (day, kind, count) VALUES (?, ?, 1) ON CONFLICT (day, kind) DO UPDATE SET count = count + 1",
        utcDay(now),
        kind,
      );
    }
    const values = {};
    for (const key of gets) {
      const [row] = this.sql.exec("SELECT value FROM markers WHERE key = ? AND expires_at > ?", key, seconds).toArray();
      values[key] = row ? row.value : null;
    }
    for (const claim of claims) {
      this.sql.exec(
        "INSERT INTO markers (key, value, expires_at) VALUES (?, ?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value, expires_at = excluded.expires_at WHERE markers.expires_at <= ?",
        claim.key,
        claim.value,
        seconds + claim.ttl,
        seconds,
      );
    }
    if (puts.length > 0 || claims.length > 0 || counts.length > 0) await this.scheduleSweep(now);
    return Response.json({ values });
  }

  async scheduleSweep(now) {
    if (this.alarmSet) return;
    if ((await this.storage.getAlarm()) === null) {
      await this.storage.setAlarm(Math.floor(now / DAY_MS) * DAY_MS + DAY_MS + 5 * 60 * 1000);
    }
    this.alarmSet = true;
  }

  async alarm() {
    const now = this.now();
    this.sql.exec("DELETE FROM markers WHERE expires_at <= ?", Math.floor(now / 1000));
    this.sql.exec("DELETE FROM daily_counts WHERE day < ?", utcDay(now - (DAILY_COUNT_DAYS - 1) * DAY_MS));
    const [left] = this.sql.exec(
      "SELECT (SELECT COUNT(*) FROM markers) + (SELECT COUNT(*) FROM daily_counts) AS n",
    ).toArray();
    this.alarmSet = false;
    if (left && left.n > 0) await this.scheduleSweep(now);
  }
}

/**
 * One round trip to the marker store: write `put` ({ key, value, ttl }), drop
 * each `release` ({ key, value }) still holding its value, count each `count`
 * kind for today, read `get`, then take each `claim` ({ key, value, ttl })
 * whose key holds nothing. Returns key -> value or null for the gets. Without
 * REPORT_MARKERS it uses KV, which keeps no counts and takes no claims. With
 * neither store it throws, unless ALLOW_UNLIMITED_REPORTS is set for local runs.
 */
export async function markerOps(env, { get = [], put = [], count = [], claim = [], release = [] } = {}) {
  const namespace = env?.REPORT_MARKERS;
  if (namespace) {
    const stub = namespace.get(namespace.idFromName(MARKERS_NAME));
    const response = await stub.fetch("https://report-markers/ops", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ get, put, count, claim, release }),
    });
    if (!response.ok) throw new Error(`The report marker store answered ${response.status}`);
    const answer = await response.json();
    const values = {};
    for (const key of get) values[key] = typeof answer?.values?.[key] === "string" ? answer.values[key] : null;
    return values;
  }
  if (!env?.RATE_LIMIT) {
    if (allowsUnlimitedReports(env)) return Object.fromEntries(get.map((key) => [key, null]));
    throw new Error("RATE_LIMIT binding is required");
  }
  await Promise.all(put.map(({ key, value, ttl }) => env.RATE_LIMIT.put(key, value, { expirationTtl: ttl })));
  const values = {};
  for (const key of get) values[key] = await env.RATE_LIMIT.get(key);
  return values;
}

/** Equal strings, compared in time that doesn't depend on where they differ. */
function sameSecret(given, expected) {
  if (typeof given !== "string" || typeof expected !== "string" || expected.length === 0) return false;
  const a = new TextEncoder().encode(given);
  const b = new TextEncoder().encode(expected);
  let difference = a.length ^ b.length;
  for (let index = 0; index < b.length; index += 1) difference |= (a[index] ?? 0) ^ b[index];
  return difference === 0;
}

/**
 * GET /stats with `Authorization: Bearer <STATS_TOKEN>`: the daily counts as
 * JSON. A missing or wrong token, or a Worker with no token or no marker store,
 * gets the same 404, so the endpoint tells a script nothing about the drops.
 */
async function statsResponse(request, env, responseHeaders) {
  const headers = { ...responseHeaders, "Content-Type": "application/json" };
  const token = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  if (!sameSecret(token, env?.STATS_TOKEN) || !env?.REPORT_MARKERS) {
    return new Response(JSON.stringify({ error: "Not found" }), { status: 404, headers });
  }
  try {
    return new Response(JSON.stringify(await dailyCounts(env)), { status: 200, headers });
  } catch (error) {
    console.error("Unable to read the daily report counts", error);
    return new Response(JSON.stringify({ error: "Counts are unavailable" }), { status: 503, headers });
  }
}

/** The daily counts from the marker store, or null when there's no store to keep them. */
export async function dailyCounts(env) {
  const namespace = env?.REPORT_MARKERS;
  if (!namespace) return null;
  const response = await namespace.get(namespace.idFromName(MARKERS_NAME)).fetch("https://report-markers/counts");
  if (!response.ok) throw new Error(`The report marker store answered ${response.status}`);
  return response.json();
}

/** Take one request from a budget: the atomic limiter binding when bound, else a KV counter. */
async function consumeBudget({ limiter, key: limiterKey, kvKey: key, max }, env) {
  if (limiter) {
    let outcome;
    try {
      outcome = await limiter.limit({ key: limiterKey });
    } catch (error) {
      console.error("Unable to evaluate the community report rate limiter", error);
      return { allowed: false, remaining: 0, retryAfter: 0, stateError: true };
    }
    if (!outcome?.success) {
      return { allowed: false, remaining: 0, retryAfter: RATE_LIMIT_WINDOW_S };
    }
    // The binding does not expose a remaining count; only `allowed` and
    // `retryAfter` are consumed by the request handler.
    return { allowed: true, remaining: max - 1, retryAfter: 0 };
  }

  if (!env?.RATE_LIMIT) {
    if (allowsUnlimitedReports(env)) {
      return { allowed: true, remaining: max, retryAfter: 0 };
    }
    return { allowed: false, remaining: 0, retryAfter: 0, configurationError: true };
  }

  let raw;
  try {
    raw = await env.RATE_LIMIT.get(key);
  } catch (error) {
    console.error("Unable to read community report rate-limit state", error);
    return { allowed: false, remaining: 0, retryAfter: 0, stateError: true };
  }

  if (raw === null) {
    // First request in window — initialize counter.
    await env.RATE_LIMIT.put(key, JSON.stringify({ count: 1, windowStart: Date.now() }), {
      expirationTtl: RATE_LIMIT_WINDOW_S,
    });
    return { allowed: true, remaining: max - 1, retryAfter: 0 };
  }

  let state;
  try {
    state = JSON.parse(raw);
  } catch (error) {
    console.error("Invalid community report rate-limit state; treating it as absent", error);
    try {
      await env.RATE_LIMIT.put(key, JSON.stringify({ count: 1, windowStart: Date.now() }), {
        expirationTtl: RATE_LIMIT_WINDOW_S,
      });
    } catch (resetError) {
      console.error("Unable to reset invalid community report rate-limit state", resetError);
    }
    return { allowed: false, remaining: 0, retryAfter: RATE_LIMIT_WINDOW_S, stateError: true };
  }
  if (
    !state ||
    Array.isArray(state) ||
    !Number.isInteger(state.count) ||
    state.count < 1 ||
    !Number.isFinite(state.windowStart) ||
    state.windowStart <= 0
  ) {
    console.error("Malformed community report rate-limit state; treating it as absent");
    try {
      await env.RATE_LIMIT.put(key, JSON.stringify({ count: 1, windowStart: Date.now() }), {
        expirationTtl: RATE_LIMIT_WINDOW_S,
      });
    } catch (resetError) {
      console.error("Unable to reset malformed community report rate-limit state", resetError);
    }
    return { allowed: false, remaining: 0, retryAfter: RATE_LIMIT_WINDOW_S, stateError: true };
  }
  const elapsed = (Date.now() - state.windowStart) / 1000;

  if (elapsed >= RATE_LIMIT_WINDOW_S) {
    // Window expired but KV TTL hasn't fired yet — reset.
    await env.RATE_LIMIT.put(key, JSON.stringify({ count: 1, windowStart: Date.now() }), {
      expirationTtl: RATE_LIMIT_WINDOW_S,
    });
    return { allowed: true, remaining: max - 1, retryAfter: 0 };
  }

  if (state.count >= max) {
    const retryAfter = Math.ceil(RATE_LIMIT_WINDOW_S - elapsed);
    return { allowed: false, remaining: 0, retryAfter };
  }

  state.count += 1;
  const ttl = Math.max(1, Math.ceil(RATE_LIMIT_WINDOW_S - elapsed));
  await env.RATE_LIMIT.put(key, JSON.stringify(state), { expirationTtl: ttl });
  return { allowed: true, remaining: max - state.count, retryAfter: 0 };
}

/**
 * The vote is part of the key so a corrective `not_spam` isn't rejected as a
 * duplicate of the spam report it corrects. Every spam type is the same vote,
 * as it is in the merge: keyed on the type, one client could store a number
 * once per type, nine times a day.
 */
function dedupKey(ip, normalizedNumber, type) {
  const vote = type === "not_spam" ? "not_spam" : "spam";
  return `dedup:${clientKey(ip, LIMITER_PREFIX_BITS)}:${vote}:${normalizedNumber}`;
}

// ── Held numbers and banned clients ───────────────────────────────────
// data/spam_numbers_held.json lists numbers a script has been flooding. The
// Worker reads it from HELD_NUMBERS_URL (unset: no holds), keeps it for five
// minutes, and keeps the last list it read when a fetch fails. A report of a
// held number is answered as stored and dropped, and the client that sent it
// is banned until the next UTC midnight: everything it sends meanwhile is
// dropped the same way. The answer matches a stored report's, so the script
// learns nothing it could adapt to.
const HELD_LIST_TTL_MS = 5 * 60 * 1000;
const HELD_LIST_RETRY_MS = 60 * 1000;
let heldList = { url: "", numbers: new Set(), expiresAt: 0 };

/** The normalized numbers in a held-numbers file; anything else in it is ignored. */
export function heldNumbersFrom(payload) {
  const numbers = new Set();
  const holds = payload && Array.isArray(payload.held) ? payload.held : [];
  for (const hold of holds) {
    const number = typeof hold?.number === "string" ? normalizePhoneNumberForReport(hold.number) : null;
    if (number && isPlausibleReportNumber(number)) numbers.add(number);
  }
  return numbers;
}

/**
 * The held numbers. A list that can't be read leaves the reports to the
 * merge, which sets held numbers aside on its own, so this fails open and
 * tries again a minute later instead of on every report.
 */
export async function heldNumbers(env, now = Date.now()) {
  const url = env?.HELD_NUMBERS_URL;
  if (!url) return new Set();
  if (heldList.url === url && now < heldList.expiresAt) return heldList.numbers;
  const last = heldList.url === url ? heldList.numbers : new Set();
  try {
    const response = await fetch(url, {
      headers: { "User-Agent": "CallShield-Worker" },
      cf: { cacheTtl: HELD_LIST_TTL_MS / 1000, cacheEverything: true },
    });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    heldList = { url, numbers: heldNumbersFrom(await response.json()), expiresAt: now + HELD_LIST_TTL_MS };
  } catch (error) {
    console.error("Unable to read the held numbers; keeping the last list", error);
    heldList = { url, numbers: last, expiresAt: now + HELD_LIST_RETRY_MS };
  }
  return heldList.numbers;
}

function banKey(ip) {
  return `ban:${clientKey(ip, LIMITER_PREFIX_BITS)}`;
}

/** True when this client reported a held number earlier in the UTC day. */
export async function isBannedClient(ip, env) {
  if (!hasClientIp(ip)) throw new Error("client IP is required");
  const key = banKey(ip);
  return (await markerOps(env, { get: [key] }))[key] !== null;
}

function banPut(ip, now) {
  return { key: banKey(ip), value: "1", ttl: dedupTtl(now) };
}

/** Ban this client until the next UTC midnight, and for five minutes at least. */
export async function banClient(ip, env, now = Date.now()) {
  if (!hasClientIp(ip)) throw new Error("client IP is required");
  await markerOps(env, { put: [banPut(ip, now)] });
}

/** Seconds a dedup marker written at `now` lasts: to the next UTC midnight, and at least DEDUP_WINDOW_S. */
export function dedupTtl(now = Date.now()) {
  const day = 24 * 60 * 60 * 1000;
  const untilMidnight = Math.ceil((Math.floor(now / day) * day + day - now) / 1000);
  return Math.max(DEDUP_WINDOW_S, untilMidnight);
}

function reportIdKey(reportId) {
  return `dedup:report:${reportId}`;
}

/** The id the app gave a report, lowercased, or "" when it has none or it isn't one. */
export function validatedReportId(value) {
  if (typeof value !== "string") return "";
  const normalized = value.trim().toLowerCase();
  return REPORT_ID_RE.test(normalized) ? normalized : "";
}

/**
 * Seconds until this client may report the number with this vote again, or 0
 * when it hasn't reported it today (read-only). The marker holds the second it
 * expires. A marker from before that (a bare "1", kept five minutes) answers
 * with the old window.
 */
export async function duplicateRetryAfter(ip, normalizedNumber, type, env) {
  if (!hasClientIp(ip)) throw new Error("client IP is required");
  const key = dedupKey(ip, normalizedNumber, type);
  return waitFromDedupMarker((await markerOps(env, { get: [key] }))[key]);
}

/** Seconds a dedup marker's value still holds the number, or 0 when there's no marker. */
function waitFromDedupMarker(value, nowMs = Date.now()) {
  if (value === null || value === undefined) return 0;
  const expiresAt = Number(value);
  const now = Math.floor(nowMs / 1000);
  if (!Number.isInteger(expiresAt) || expiresAt <= now || expiresAt - now > 24 * 60 * 60) return DEDUP_WINDOW_S;
  return expiresAt - now;
}

/**
 * Check per-client + per-number + per-vote dedup (read-only). Returns true if
 * this client already reported the number with this vote today, or a report
 * with this id was stored. The markers are written by recordDedup ONLY after
 * the report is durably stored — writing them up front turned any failed
 * GitHub PUT into a "Duplicate report" lockout that silently dropped the
 * report on retry.
 */
export async function checkDedup(ip, normalizedNumber, type, env, reportId = "") {
  if ((await duplicateRetryAfter(ip, normalizedNumber, type, env)) > 0) return true;
  return isStoredReport(reportId, env);
}

/**
 * True when a report with this id was stored in the last REPORT_ID_DEDUP_S.
 * Unlike a client-key match, which a household or carrier NAT shares, an id
 * match means this very report.
 */
export async function isStoredReport(reportId, env) {
  if (!reportId) return false;
  const key = reportIdKey(reportId);
  return isStoredMarker((await markerOps(env, { get: [key] }))[key]);
}

/** A report-id marker that says the report is stored; a claim only says a store is under way. */
function isStoredMarker(value) {
  return value !== null && value !== undefined && value !== REPORT_CLAIM;
}

/**
 * Take a report's id for the store that's about to run. "claimed" means this
 * request holds it, "in_flight" that another request is storing this report
 * right now, and "stored" that it's stored. The marker store takes the claim
 * atomically, so of two copies sent at once only one reaches GitHub. KV can't,
 * so without the marker store every report is "claimed".
 */
async function claimReportId(reportId, env) {
  const key = reportIdKey(reportId);
  const value = (await markerOps(env, { get: [key], claim: [{ key, value: REPORT_CLAIM, ttl: REPORT_CLAIM_TTL_S }] }))[key];
  if (value === null) return "claimed";
  if (value === REPORT_CLAIM) return "in_flight";
  return "stored";
}

/** Whether GitHub holds this report file. Anything but a plain 200 reads as no. */
async function reportFileExists(reportFileUrl, env) {
  try {
    const response = await fetch(`${reportFileUrl}?ref=master`, {
      method: "HEAD",
      headers: {
        "Authorization": `Bearer ${env.GITHUB_TOKEN}`,
        "User-Agent": "CallShield-Worker",
      },
    });
    return response.status === 200;
  } catch (error) {
    console.error("Unable to look for a stored report", error);
    return false;
  }
}

/** Drop this request's claim on a report id, where the store didn't take the report. */
async function releaseReportId(reportId, env) {
  try {
    await markerOps(env, { release: [{ key: reportIdKey(reportId), value: REPORT_CLAIM }] });
  } catch (error) {
    // The claim then lapses after REPORT_CLAIM_TTL_S, and the app's retry stores the report.
    console.error("Unable to release a report id claim", error);
  }
}

/**
 * The handler's whole check in one round trip: whether this report's id is
 * stored, how long this client must wait to report the number with this vote
 * again, and whether the client is banned.
 */
async function reportState(ip, normalizedNumber, type, reportId, env) {
  const keys = { ban: banKey(ip), dedup: dedupKey(ip, normalizedNumber, type), id: reportId ? reportIdKey(reportId) : "" };
  const values = await markerOps(env, { get: [keys.ban, keys.dedup, ...(keys.id ? [keys.id] : [])] });
  const stored = keys.id ? isStoredMarker(values[keys.id]) : false;
  return {
    stored,
    duplicateWait: stored ? 0 : waitFromDedupMarker(values[keys.dedup]),
    banned: values[keys.ban] !== null,
  };
}

/**
 * Mark this (client, number, vote), and the report's id, as reported, and
 * count each of `count` for today. Call after a successful store.
 */
export async function recordDedup(ip, normalizedNumber, type, env, reportId = "", count = []) {
  if (!hasClientIp(ip)) throw new Error("client IP is required");
  const now = Date.now();
  const ttl = dedupTtl(now);
  const put = [{ key: dedupKey(ip, normalizedNumber, type), value: String(Math.floor(now / 1000) + ttl), ttl }];
  if (reportId) put.push({ key: reportIdKey(reportId), value: "1", ttl: REPORT_ID_DEDUP_S });
  await markerOps(env, { put, count });
}

/** Count events for today, where the store keeps counts. A failure costs the count, never the request. */
async function countReport(env, count, put = []) {
  try {
    await markerOps(env, { put, count });
  } catch (error) {
    console.error("Unable to update the report markers", error);
  }
}

function sentByTheApp(request) {
  return /^okhttp\//i.test(request.headers.get("user-agent") || "");
}

/**
 * CallShield Community Reports Worker
 * Deploy to Cloudflare Workers (free tier: 100K requests/day)
 *
 * Setup:
 *   1. Create a Cloudflare account (free)
 *   2. Install dependencies: npm install
 *   3. npx wrangler login
 *   4. Create a fine-grained GitHub PAT with ONLY "Contents: Read and write" on this repo
 *   5. npx wrangler secret put GITHUB_TOKEN (paste the PAT)
 *   6. npx wrangler secret put REPORTER_BUCKET_SECRET (32+ random characters)
 *   7. Set REPORT_SEAL_PUBLIC_KEY in wrangler.toml to the public key that
 *      `py -3.11 scripts/report_seal.py keygen` printed (the same one as
 *      data/report-seal-public.txt). Without it every report is answered 503.
 *   8. npx wrangler deploy (automatically provisions RATE_LIMIT)
 *
 * The worker receives anonymous spam reports, seals each one under that key
 * and creates files in data/reports/ via the GitHub API. The file name and the
 * commit message never name the number. The maintainer merges them into the main database
 * periodically by running scripts/merge_community_reports.py locally (this
 * project builds and publishes from a workstation, not CI).
 *
 * Rate limiting: per-client burst limit (5 reports/60 s) via the atomic
 * REPORT_LIMITER rate-limiting binding declared in wrangler.toml (KV counter
 * fallback when unbound), plus per-client+number+vote dedup in KV (one client
 * reports a number as spam, or as not spam, once a UTC day). A client is an
 * IPv4 address or an IPv6 /64. Reports of a held number (HELD_NUMBERS_URL)
 * are dropped, and so is everything the client that sent one reports for the
 * rest of the UTC day.
 */

export default {
  async fetch(request, env, ctx) {
    const responseHeaders = {
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
    };

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 405, headers: { ...responseHeaders, "Allow": "GET, POST" } });
    }

    if (request.method === "GET" && new URL(request.url).pathname === "/stats") {
      return statsResponse(request, env, responseHeaders);
    }

    if (request.method === "GET") {
      return new Response(`<!DOCTYPE html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>CallShield Community Reports</title>
<style>*{margin:0;padding:0;box-sizing:border-box}body{background:#000;color:#cdd6f4;font-family:-apple-system,system-ui,sans-serif;display:flex;justify-content:center;align-items:center;min-height:100vh;padding:20px}
.card{background:#1a1a1a;border-radius:20px;padding:40px;max-width:500px;text-align:center}
h1{color:#a6e3a1;font-size:28px;margin-bottom:8px}
.shield{font-size:64px;margin-bottom:16px}
p{color:#bac2de;font-size:14px;line-height:1.6;margin-bottom:16px}
a{color:#89b4fa;text-decoration:none}a:hover{text-decoration:underline}
.badge{display:inline-block;background:#a6e3a1;color:#000;padding:4px 12px;border-radius:8px;font-size:12px;font-weight:bold}
code{background:#252525;padding:2px 6px;border-radius:4px;font-size:12px;color:#fab387}
</style></head><body><div class="card">
<div class="shield">&#128737;</div>
<h1>CallShield</h1>
<p class="badge">Community Reports API</p>
<p style="margin-top:16px">This endpoint receives anonymous spam number reports from the CallShield Android app.</p>
<p>When users block a spam call or tap "Contribute to Community Database", the number is submitted here and merged into the open-source spam database on GitHub.</p>
<p><strong>How it works:</strong><br>
<code>POST</code> with <code>{"number":"+442079460018","type":"spam"}</code></p>
<p>SMS spam reports may include redacted <code>sms_domains</code> and <code>sms_url_indicators</code>; raw SMS bodies are ignored.</p>
<p><a href="https://github.com/SysAdminDoc/CallShield">View on GitHub</a> &middot; <a href="https://github.com/SysAdminDoc/CallShield/releases">Download APK</a></p>
<p style="color:#6c7086;font-size:11px;margin-top:16px">No accounts are used. SMS message text is not stored.</p>
</div></body></html>`, {
        status: 200, headers: { ...responseHeaders, "Content-Type": "text/html;charset=UTF-8" }
      });
    }

    if (request.method !== "POST") {
      return new Response(JSON.stringify({ error: "POST only" }), {
        status: 405, headers: { ...responseHeaders, "Allow": "GET, POST", "Content-Type": "application/json" }
      });
    }

    // Settles when this request's work is done; see the store below.
    let finished = () => {};
    try {
      // The client is a native Android app and needs no CORS. Requiring JSON
      // and refusing browser-originated requests prevents cross-site pages
      // from turning their visitors into a distributed report flood.
      const contentType = request.headers.get("content-type") || "";
      const origin = request.headers.get("origin");
      const fetchSite = request.headers.get("sec-fetch-site");
      if (origin || fetchSite === "cross-site") {
        return new Response(JSON.stringify({ error: "Browser-originated reports are not accepted" }), {
          status: 403, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }
      if (!/^application\/json(?:\s*;|$)/i.test(contentType)) {
        return new Response(JSON.stringify({ error: "Content-Type must be application/json" }), {
          status: 415, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }

      const configuration = validateReportEnvironment(env);
      if (!configuration.ready) {
        console.error("Community report worker is missing required bindings:", configuration.missing.join(", "));
        return new Response(JSON.stringify({ error: "Reporting service is temporarily unavailable" }), {
          status: 503, headers: { ...responseHeaders, "Retry-After": "300", "Content-Type": "application/json" }
        });
      }
      // A report is never stored unsealed. Without a key that imports, nothing
      // is spent or stored, and the app's outbox sends the report again later.
      let seal;
      try {
        seal = await reportSealKey(env);
      } catch (error) {
        console.error("REPORT_SEAL_PUBLIC_KEY can't be used, so no report is stored:", error?.message ?? error);
        return new Response(JSON.stringify({ error: "Reporting service is temporarily unavailable" }), {
          status: 503, headers: { ...responseHeaders, "Retry-After": "300", "Content-Type": "application/json" }
        });
      }

      // Reject oversized payloads (10KB limit). The header check is a cheap
      // fast path; the authoritative check is on the actual body below,
      // because a chunked request carries no Content-Length at all.
      const contentLength = parseInt(request.headers.get("content-length") || "0", 10);
      if (contentLength > MAX_BODY_BYTES) {
        return new Response(JSON.stringify({ error: "Payload too large" }), {
          status: 413, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }

      // Per-IP burst rate limit (KV-backed, persists across isolates)
      const clientIp = getClientIp(request);
      if (!clientIp) {
        return new Response(JSON.stringify({ error: "A client IP is required" }), {
          status: 400, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }
      const rl = await checkRateLimit(clientIp, env);
      if (rl.identityError) {
        return new Response(JSON.stringify({ error: "A client IP is required" }), {
          status: 400, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }
      if (!rl.allowed) {
        return budgetRefusal(rl, responseHeaders);
      }

      const bodyText = await readBoundedText(request);
      if (bodyText === null) {
        return new Response(JSON.stringify({ error: "Payload too large" }), {
          status: 413, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }
      let body;
      try {
        body = JSON.parse(bodyText);
      } catch (_error) {
        return new Response(JSON.stringify({ error: "Request body must be valid JSON" }), {
          status: 400, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }
      if (!body || typeof body !== "object" || Array.isArray(body)) {
        return new Response(JSON.stringify({ error: "Request body must be a JSON object" }), {
          status: 400, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }
      const number = body.number;

      // Validate type against allowed values
      const VALID_TYPES = ["spam", "robocall", "scam", "telemarketer", "debt_collector", "sms_spam", "not_spam", "ai_voice", "unknown"];
      const type = VALID_TYPES.includes(body.type) ? body.type : "unknown";
      const smsReportFields = sanitizeSmsReportFields(body);
      const reportId = validatedReportId(body.report_id);

      const normalized = normalizePhoneNumberForReport(number);
      if (!normalized || !isPlausibleReportNumber(normalized)) {
        return new Response(JSON.stringify({ error: "Invalid phone number" }), {
          status: 400, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }

      // Held numbers and banned clients come before the duplicate checks, so
      // a script's repeat gets the same answer as its first report. One read
      // of the marker store answers all three.
      const held = (await heldNumbers(env)).has(normalized);
      const { stored, duplicateWait, banned } = await reportState(clientIp, normalized, type, reportId, env);
      if (held || banned) {
        const kind = held ? "held" : "banned";
        await countReport(
          env,
          sentByTheApp(request) ? [kind, `${kind}_app`] : [kind],
          held && !banned ? [banPut(clientIp, Date.now())] : [],
        );
        // No address: the network and user agent are what a later rule could
        // match, and this line only shows in a live `wrangler tail`.
        console.log(
          `dropped report: ${held ? "held number" : "banned client"} ${maskReportNumber(normalized)} ${type}`,
          JSON.stringify({
            asn: request.cf?.asn ?? null,
            org: request.cf?.asOrganization ?? null,
            country: request.cf?.country ?? null,
            ua: request.headers.get("user-agent") || "",
            id: Boolean(reportId),
          }),
        );
        return new Response(JSON.stringify({ success: true, number: normalized }), {
          status: 200, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }

      // The report's own id catches a resend, even from another network, and
      // only that match means this very report is stored, which the app treats
      // as sent. The per-client + per-number + per-vote marker stops a replay
      // for the rest of the UTC day, but a household or carrier NAT shares one
      // client key, so its match can be someone else's report: that answer is
      // a plain "try later", and the app's outbox sends it the next day. Both
      // markers are written only after a successful store.
      if (stored || duplicateWait > 0) {
        await countReport(env, ["duplicate"]);
        const answer = stored
          ? { error: "Duplicate report, already submitted", already_stored: true }
          : { error: "Duplicate report, try again later" };
        return new Response(JSON.stringify(answer), {
          status: 429,
          headers: {
            ...responseHeaders,
            "Content-Type": "application/json",
            "Retry-After": String(stored ? DEDUP_WINDOW_S : duplicateWait),
          },
        });
      }

      // From here the report may be stored, and the app can hang up while
      // GitHub is still writing it (a dropped connection, a switch to another
      // network, OkHttp retrying on another route). Cloudflare cancels a
      // request's work when its client goes, which stored the report without
      // its markers, so the app's resend was stored again. waitUntil holds the
      // request until this work ends (30 s at most after the hang-up).
      ctx?.waitUntil?.(new Promise((resolve) => {
        finished = resolve;
      }));
      if (reportId) {
        const claim = await claimReportId(reportId, env);
        if (claim !== "claimed") {
          await countReport(env, ["duplicate"]);
          const answer = claim === "stored"
            ? { error: "Duplicate report, already submitted", already_stored: true }
            : { error: "Duplicate report, try again later" };
          return new Response(JSON.stringify(answer), {
            status: 429,
            headers: {
              ...responseHeaders,
              "Content-Type": "application/json",
              "Retry-After": String(claim === "stored" ? DEDUP_WINDOW_S : IN_FLIGHT_RETRY_S),
            },
          });
        }
      }

      const worldwide = await takeWorkerBudget(env);
      if (!worldwide.allowed) {
        if (reportId) await releaseReportId(reportId, env);
        return budgetRefusal(worldwide, responseHeaders);
      }

      // Create report file via GitHub API
      const timestamp = new Date().toISOString();
      const reporterBucket = await deriveReporterBucket(
        clientIp,
        timestamp,
        env.REPORTER_BUCKET_SECRET,
      );
      const reporterDevice = await deriveReporterDevice(
        clientIp,
        timestamp,
        env.REPORTER_BUCKET_SECRET,
      );
      // A report with an id is stored under that id, so one report has one
      // path and GitHub refuses a second copy of it (see reportFileUrl below).
      // Neither the path nor the commit message names the number.
      const filename = reportId
        ? `r_${reportId}.json`
        : `r_${Date.now()}_${crypto.randomUUID().substring(0, 8)}.json`;
      const reportFileUrl = `https://api.github.com/repos/SysAdminDoc/CallShield/contents/data/reports/${filename}`;
      const report = {
        number: normalized,
        type: type,
        reported_at: timestamp,
        source: "community_app",
        reporter_bucket: reporterBucket,
        reporter_device: reporterDevice,
      };
      if (reportId) {
        report.report_id = reportId;
      }
      if (smsReportFields.sms_domains.length > 0) {
        report.sms_domains = smsReportFields.sms_domains;
      }
      if (smsReportFields.sms_url_indicators.length > 0) {
        report.sms_url_indicators = smsReportFields.sms_url_indicators;
      }
      const content = JSON.stringify(await sealReport(JSON.stringify(report, null, 2), timestamp, seal), null, 2);

      const storeReport = async () => {
        try {
          return await fetch(
            reportFileUrl,
            {
              method: "PUT",
              headers: {
                "Authorization": `Bearer ${env.GITHUB_TOKEN}`,
                "Content-Type": "application/json",
                "User-Agent": "CallShield-Worker",
              },
              body: JSON.stringify({
                message: reportId ? `Community report ${reportId.slice(0, 8)}` : "Community report",
                content: btoa(content),
                branch: "master"
              })
            }
          );
        } catch (error) {
          await countReport(env, ["failed"]);
          throw error;
        }
      };

      // GitHub answers 422 to a PUT with no sha on a path that's there. For a
      // report with an id that means an earlier try stored it and this Worker
      // never heard back (2026-12-02: the answer was lost, no marker went in,
      // the claim lapsed and the resend became a second file). The file is
      // looked for, since a 422 can also be GitHub refusing the content, and
      // after a 409 too, which GitHub gives a write that met another one.
      const isThere = async (response) =>
        (response.status === 422 || response.status === 409) &&
        reportId !== "" &&
        (await reportFileExists(reportFileUrl, env));
      let githubResponse = await storeReport();
      let alreadyThere = await isThere(githubResponse);
      if (githubResponse.status === 409 && !alreadyThere) {
        await githubResponse.body?.cancel();
        await new Promise((resolve) => setTimeout(resolve, CONFLICT_RETRY_MS * (1 + Math.random())));
        githubResponse = await storeReport();
        alreadyThere = await isThere(githubResponse);
      }
      if (!githubResponse.ok && !alreadyThere) {
        await countReport(env, ["failed"]);
        const err = await githubResponse.text();
        console.error("GitHub API error:", githubResponse.status, err);
        // GitHub didn't take it, so the app's retry must be free to store it.
        if (reportId) await releaseReportId(reportId, env);
        // Surface rate limiting to the client so it can back off
        const retryAfter = githubRetryAfter(githubResponse, err);
        if (retryAfter !== null) {
          return new Response(JSON.stringify({ error: "Rate limited, please retry later" }), {
            status: 429, headers: { ...responseHeaders, "Content-Type": "application/json", "Retry-After": String(retryAfter) }
          });
        }
        // A token GitHub won't accept stays refused until the maintainer
        // replaces it, so the client backs off as it does for a missing binding.
        if (githubResponse.status === 401 || githubResponse.status === 403) {
          return new Response(JSON.stringify({ error: "Reporting service is temporarily unavailable" }), {
            status: 503, headers: { ...responseHeaders, "Retry-After": "300", "Content-Type": "application/json" }
          });
        }
        return new Response(JSON.stringify({ error: "Failed to submit report" }), {
          status: 500, headers: { ...responseHeaders, "Content-Type": "application/json" }
        });
      }

      // Only now that the report is durably stored does the dedup marker go
      // in — a failed PUT above leaves the pair unmarked so the client's
      // retry actually retries instead of eating a day-long duplicate 429.
      // The report is committed whatever happens here, so a failed marker
      // write must not turn into a 500 that makes the client submit it again.
      try {
        await recordDedup(clientIp, normalized, type, env, reportId, ["stored"]);
      } catch (error) {
        console.error("Report stored, but its dedup marker could not be written", error);
      }

      return new Response(JSON.stringify({ success: true, number: normalized }), {
        status: 200, headers: { ...responseHeaders, "Content-Type": "application/json" }
      });

    } catch (error) {
      console.error("Community report worker failed", error);
      return new Response(JSON.stringify({ error: "Reporting service is temporarily unavailable" }), {
        status: 500, headers: { ...responseHeaders, "Content-Type": "application/json" }
      });
    } finally {
      finished();
    }
  }
};
