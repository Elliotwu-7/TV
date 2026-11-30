import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import dns from 'node:dns/promises';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const PORT = Number(process.env.PORT || 8787);
const HOST = process.env.HOST || '0.0.0.0';
const DATA_DIR = path.resolve(process.env.DATA_DIR || path.join(__dirname, 'data'));
const STORE_PATH = path.join(DATA_DIR, 'store.json');
const PUBLIC_DIR = path.join(__dirname, 'public');
const ADMIN_USER = process.env.ADMIN_USER || 'admin';
const DEFAULT_ADMIN_PASS = process.env.ADMIN_PASS || 'z10box2026';
const SESSION_SECRET = process.env.SESSION_SECRET || crypto.createHash('sha256').update(`${ADMIN_USER}:${DEFAULT_ADMIN_PASS}:z10-sub-v1`).digest('hex');
const SESSION_COOKIE = 'z10_sub_session';
const SESSION_TTL_MS = 7 * 24 * 60 * 60 * 1000;
const MAX_HISTORY = 15;

// Known GFW / polluted IP prefixes frequently returned for blocked MacCMS domains
const SUSPICIOUS_IPS = new Set([
  '199.16.158.9', '199.59.149.201', '199.59.150.44', '75.126.150.210',
  '192.133.77.197', '98.159.108.58', '162.125.83.1', '69.63.176.143',
  '108.160.169.186', '185.60.219.41', '208.101.60.87', '31.13.64.1',
  '157.240.1.35', '128.242.240.1', '202.160.128.1'
]);

const SENSITIVE_KEYS = new Set(['采集集合', 'js集合', 'php集合', 'python集合']);

function ensureDir(dir) {
  fs.mkdirSync(dir, { recursive: true });
}

function hashPassword(password, salt = crypto.randomBytes(16).toString('hex')) {
  const hash = crypto.scryptSync(String(password), salt, 32).toString('hex');
  return `${salt}:${hash}`;
}

function verifyPassword(password, stored) {
  if (!stored || !stored.includes(':')) return false;
  const [salt, expected] = stored.split(':');
  const actual = crypto.scryptSync(String(password), salt, 32).toString('hex');
  return crypto.timingSafeEqual(Buffer.from(actual, 'hex'), Buffer.from(expected, 'hex'));
}

function createId(prefix) {
  return `${prefix}_${crypto.randomBytes(6).toString('hex')}`;
}

function loadSeedData() {
  const bootstrapCandidates = [
    path.join(__dirname, 'seed', 'bootstrap.json'),
    path.resolve(__dirname, '../app/src/main/assets/z10/bootstrap.json')
  ];
  const liveCandidates = [
    path.join(__dirname, 'seed', 'live.json'),
    path.resolve(__dirname, '../app/src/main/assets/z10/live.json')
  ];
  const bootstrapPath = bootstrapCandidates.find(p => fs.existsSync(p)) || '';
  const livePath = liveCandidates.find(p => fs.existsSync(p)) || '';
  let vodSites = [];
  let parses = [];
  let rules = [];
  let lives = [];

  if (bootstrapPath && fs.existsSync(bootstrapPath)) {
    try {
      const bs = JSON.parse(fs.readFileSync(bootstrapPath, 'utf8'));
      parses = Array.isArray(bs.parses) ? bs.parses : [];
      rules = Array.isArray(bs.rules) ? bs.rules : [];
      vodSites = (Array.isArray(bs.sites) ? bs.sites : []).map((s, idx) => ({
        id: createId('vod'),
        key: String(s.key || s.name || `site_${idx + 1}`),
        name: String(s.name || s.key || `源 ${idx + 1}`),
        type: Number.isFinite(Number(s.type)) ? Number(s.type) : 1,
        api: String(s.api || ''),
        ext: s.ext == null ? '' : (typeof s.ext === 'string' ? s.ext : JSON.stringify(s.ext)),
        playUrl: String(s.playUrl || ''),
        searchable: s.searchable == null ? 1 : Number(s.searchable),
        quickSearch: s.quickSearch == null ? 1 : Number(s.quickSearch),
        changeable: s.changeable == null ? 1 : Number(s.changeable),
        categories: Array.isArray(s.categories) ? s.categories.map(String) : [],
        style: s.style && typeof s.style === 'object' ? s.style : { type: 'rect', ratio: 1.33 },
        enabled: true,
        sensitive: SENSITIVE_KEYS.has(String(s.key || '')),
        note: SENSITIVE_KEYS.has(String(s.key || '')) ? '默认隐藏（车机 5 连击版本号解锁）' : '内置高速直链源',
        lastProbe: null
      }));
    } catch (err) {
      console.error('Failed to read bootstrap.json seed:', err.message);
    }
  }

  if (livePath && fs.existsSync(livePath)) {
    try {
      const lv = JSON.parse(fs.readFileSync(livePath, 'utf8'));
      lives = (Array.isArray(lv) ? lv : []).map((item, idx) => ({
        id: createId('live'),
        name: String(item.name || `直播源 ${idx + 1}`),
        url: Array.isArray(item.urls) && item.urls.length ? String(item.urls[0]) : String(item.url || ''),
        mirrors: Array.isArray(item.urls) ? item.urls.slice(1).map(String) : [],
        ua: String(item.ua || ''),
        epg: String(item.epg || ''),
        enabled: true,
        note: '内置直播源',
        lastProbe: null
      }));
    } catch (err) {
      console.error('Failed to read live.json seed:', err.message);
    }
  }

  if (!vodSites.length) {
    vodSites = [
      {
        id: createId('vod'),
        key: '360资源',
        name: '360资源',
        type: 1,
        api: 'https://360zy.com/api.php/provide/vod/',
        ext: '',
        playUrl: '',
        searchable: 1,
        quickSearch: 1,
        changeable: 1,
        categories: ['国产剧', '动作片', '喜剧片', '爱情片', '科幻片', '剧情片', '战争片', '恐怖片', '悬疑片', '犯罪片', '香港剧', '韩国剧', '欧美剧', '大陆综艺', '国产动漫', '日韩动漫', '爽文短剧'],
        style: { type: 'rect', ratio: 1.33 },
        enabled: true,
        sensitive: false,
        note: '默认主力直链源',
        lastProbe: null
      }
    ];
  }

  const firstVisible = vodSites.find(s => s.enabled && !s.sensitive) || vodSites[0];
  const firstLive = lives.find(l => l.enabled) || lives[0];
  const now = Date.now();

  return {
    schemaVersion: 1,
    version: 1,
    vodVersion: 1,
    liveVersion: 1,
    updatedAt: now,
    defaultHome: firstVisible ? firstVisible.key : '',
    defaultLive: firstLive ? firstLive.name : '',
    admin: {
      username: ADMIN_USER,
      passwordHash: hashPassword(DEFAULT_ADMIN_PASS)
    },
    vodSites,
    liveSources: lives,
    parses,
    rules,
    history: []
  };
}

let store;

function loadStore() {
  ensureDir(DATA_DIR);
  if (fs.existsSync(STORE_PATH)) {
    try {
      const parsed = JSON.parse(fs.readFileSync(STORE_PATH, 'utf8'));
      if (parsed && Array.isArray(parsed.vodSites)) {
        if (!parsed.admin || !parsed.admin.passwordHash) {
          parsed.admin = { username: ADMIN_USER, passwordHash: hashPassword(DEFAULT_ADMIN_PASS) };
        }
        return parsed;
      }
    } catch (err) {
      console.error('Corrupted store.json, recreating from seed:', err.message);
    }
  }
  const initial = loadSeedData();
  writeStoreAtomic(initial);
  return initial;
}

function writeStoreAtomic(data) {
  ensureDir(DATA_DIR);
  const tmp = `${STORE_PATH}.${process.pid}.${Date.now()}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(data, null, 2), 'utf8');
  fs.renameSync(tmp, STORE_PATH);
}

function snapshotCurrent(reason) {
  const snap = {
    version: store.version,
    vodVersion: store.vodVersion,
    liveVersion: store.liveVersion,
    updatedAt: store.updatedAt,
    reason: reason || '自动快照',
    defaultHome: store.defaultHome,
    defaultLive: store.defaultLive,
    vodSites: structuredClone(store.vodSites),
    liveSources: structuredClone(store.liveSources),
    parses: structuredClone(store.parses),
    rules: structuredClone(store.rules)
  };
  store.history = [snap, ...(store.history || [])].slice(0, MAX_HISTORY);
}

function commitChange({ vodChanged = false, liveChanged = false, reason = '更新配置', saveSnapshot = true } = {}) {
  if (saveSnapshot) snapshotCurrent(reason);
  store.version += 1;
  if (vodChanged) store.vodVersion += 1;
  if (liveChanged) store.liveVersion += 1;
  store.updatedAt = Date.now();

  // Ensure defaultHome points to an enabled non-sensitive site if possible
  const enabledVisible = store.vodSites.filter(s => s.enabled && !s.sensitive);
  if (enabledVisible.length && !enabledVisible.some(s => s.key === store.defaultHome)) {
    store.defaultHome = enabledVisible[0].key;
  } else if (!enabledVisible.length) {
    const anyEnabled = store.vodSites.find(s => s.enabled);
    store.defaultHome = anyEnabled ? anyEnabled.key : '';
  }

  const enabledLives = store.liveSources.filter(l => l.enabled);
  if (enabledLives.length && !enabledLives.some(l => l.name === store.defaultLive)) {
    store.defaultLive = enabledLives[0].name;
  } else if (!enabledLives.length) {
    store.defaultLive = '';
  }

  writeStoreAtomic(store);
}

function buildPublicVodPayload() {
  const enabledSites = store.vodSites
    .filter(s => s.enabled && s.api)
    .map(s => {
      const obj = {
        key: s.key,
        name: s.name,
        type: s.type,
        api: s.api,
        searchable: s.searchable,
        quickSearch: s.quickSearch,
        changeable: s.changeable,
        style: s.style || { type: 'rect', ratio: 1.33 }
      };
      if (s.categories && s.categories.length) obj.categories = s.categories;
      if (s.ext) obj.ext = s.ext;
      if (s.playUrl) obj.playUrl = s.playUrl;
      return obj;
    });

  // Put defaultHome first among non-sensitive sites so older clients also pick it naturally
  if (store.defaultHome) {
    const idx = enabledSites.findIndex(s => s.key === store.defaultHome);
    if (idx > 0) {
      const [item] = enabledSites.splice(idx, 1);
      enabledSites.unshift(item);
    }
  }

  return {
    z10Meta: {
      version: store.vodVersion,
      globalVersion: store.version,
      updatedAt: store.updatedAt,
      defaultHome: store.defaultHome
    },
    sites: enabledSites,
    parses: store.parses || [],
    rules: store.rules || []
  };
}

function buildPublicLivePayload() {
  const enabledLives = store.liveSources
    .filter(l => l.enabled && l.url)
    .map(l => {
      const item = {
        name: l.name,
        type: 0,
        url: l.url
      };
      if (l.ua) item.ua = l.ua;
      if (l.epg) item.epg = l.epg;
      if (l.mirrors && l.mirrors.length) item.urls = [l.url, ...l.mirrors];
      return item;
    });

  if (store.defaultLive) {
    const idx = enabledLives.findIndex(l => l.name === store.defaultLive);
    if (idx > 0) {
      const [item] = enabledLives.splice(idx, 1);
      enabledLives.unshift(item);
    }
  }

  return {
    z10Meta: {
      version: store.liveVersion,
      globalVersion: store.version,
      updatedAt: store.updatedAt,
      defaultLive: store.defaultLive
    },
    lives: enabledLives
  };
}

function makeEtag(text) {
  return `"${crypto.createHash('sha1').update(text).digest('hex').slice(0, 16)}"`;
}

function signToken(username) {
  const payload = Buffer.from(JSON.stringify({ u: username, exp: Date.now() + SESSION_TTL_MS })).toString('base64url');
  const sig = crypto.createHmac('sha256', SESSION_SECRET).update(payload).digest('base64url');
  return `${payload}.${sig}`;
}

function verifyToken(token) {
  if (!token || !token.includes('.')) return null;
  const [payload, sig] = token.split('.', 2);
  const expected = crypto.createHmac('sha256', SESSION_SECRET).update(payload).digest('base64url');
  if (sig.length !== expected.length || !crypto.timingSafeEqual(Buffer.from(sig), Buffer.from(expected))) return null;
  try {
    const data = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
    if (!data || !data.u || data.exp < Date.now()) return null;
    return data;
  } catch {
    return null;
  }
}

function parseCookies(req) {
  const out = {};
  const header = req.headers.cookie || '';
  for (const part of header.split(';')) {
    const idx = part.indexOf('=');
    if (idx > 0) {
      const k = part.slice(0, idx).trim();
      const v = part.slice(idx + 1).trim();
      out[k] = decodeURIComponent(v);
    }
  }
  return out;
}

function getAuthUser(req) {
  const auth = req.headers.authorization || '';
  if (auth.startsWith('Bearer ')) {
    const data = verifyToken(auth.slice(7).trim());
    if (data) return data.u;
  }
  const cookies = parseCookies(req);
  if (cookies[SESSION_COOKIE]) {
    const data = verifyToken(cookies[SESSION_COOKIE]);
    if (data) return data.u;
  }
  return null;
}

function sendJson(res, status, obj, extraHeaders = {}) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-cache',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'GET, POST, PUT, DELETE, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type, Authorization, If-None-Match',
    ...extraHeaders
  });
  res.end(body);
}

function sendPublicCachedJson(req, res, obj) {
  const body = JSON.stringify(obj);
  const etag = makeEtag(body);
  const inm = req.headers['if-none-match'];
  if (inm && inm === etag) {
    res.writeHead(304, {
      'ETag': etag,
      'Cache-Control': 'no-cache',
      'Access-Control-Allow-Origin': '*'
    });
    res.end();
    return;
  }
  res.writeHead(200, {
    'Content-Type': 'application/json; charset=utf-8',
    'ETag': etag,
    'Cache-Control': 'no-cache',
    'Access-Control-Allow-Origin': '*'
  });
  res.end(body);
}

async function readBody(req, maxBytes = 2 * 1024 * 1024) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > maxBytes) throw new Error('请求体过大');
    chunks.push(chunk);
  }
  const text = Buffer.concat(chunks).toString('utf8');
  return text ? JSON.parse(text) : {};
}

async function fetchWithTimeout(url, { timeoutMs = 7000, headers = {} } = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  const t0 = performance.now();
  try {
    const resp = await fetch(url, {
      method: 'GET',
      redirect: 'follow',
      signal: controller.signal,
      headers: {
        'User-Agent': 'Mozilla/5.0 Z10BOX/1.0',
        ...headers
      }
    });
    const ms = Math.round(performance.now() - t0);
    return { resp, ms };
  } finally {
    clearTimeout(timer);
  }
}

async function probeVodSite(site) {
  const checkedAt = Date.now();
  const baseResult = {
    checkedAt,
    status: 'dead', // healthy | slow | dead
    ip: '',
    listMs: null,
    detailMs: null,
    m3u8Ms: null,
    tsSpeedKbps: null,
    classCount: 0,
    playFrom: '',
    message: ''
  };

  if (!site.api || !/^https?:\/\//i.test(site.api)) {
    return { ...baseResult, message: '无效 API 地址' };
  }

  let parsedUrl;
  try {
    parsedUrl = new URL(site.api);
  } catch {
    return { ...baseResult, message: 'URL 格式错误' };
  }

  try {
    const addr = await dns.lookup(parsedUrl.hostname);
    baseResult.ip = addr.address;
    if (SUSPICIOUS_IPS.has(addr.address)) {
      return { ...baseResult, status: 'dead', message: `疑似 DNS 污染 (${addr.address})` };
    }
  } catch (err) {
    return { ...baseResult, status: 'dead', message: `DNS 解析失败: ${err.code || err.message}` };
  }

  if (site.type === 4) {
    try {
      const sep = site.api.includes('?') ? '&' : '?';
      const { resp, ms } = await fetchWithTimeout(`${site.api}${sep}filter=true`, { timeoutMs: 7000 });
      baseResult.listMs = ms;
      if (!resp.ok) return { ...baseResult, message: `HTTP ${resp.status}` };
      const text = await resp.text();
      const json = JSON.parse(text);
      baseResult.classCount = Array.isArray(json.class) ? json.class.length : 0;
      const listCount = Array.isArray(json.list) ? json.list.length : 0;
      if (!baseResult.classCount && !listCount) return { ...baseResult, message: '返回空数据' };
      return {
        ...baseResult,
        status: ms > 3500 ? 'slow' : 'healthy',
        message: `Type 4 正常 (分类 ${baseResult.classCount}, 列表 ${listCount})`
      };
    } catch (err) {
      return { ...baseResult, message: err.name === 'AbortError' ? '连接超时 (>7s)' : `请求失败: ${err.message}` };
    }
  }

  // Standard MacCMS JSON/XML (type 1 / 0)
  try {
    const { resp, ms } = await fetchWithTimeout(site.api, { timeoutMs: 7000 });
    baseResult.listMs = ms;
    if (!resp.ok) return { ...baseResult, message: `列表 HTTP ${resp.status}` };
    const text = await resp.text();
    let json;
    try {
      json = JSON.parse(text);
    } catch {
      return { ...baseResult, message: '列表返回非 JSON' };
    }
    const list = Array.isArray(json.list) ? json.list : [];
    const classes = Array.isArray(json.class) ? json.class : [];
    baseResult.classCount = classes.length;
    if (!list.length) return { ...baseResult, message: '片单为空' };

    const vid = list[0].vod_id;
    const sep = site.api.includes('?') ? '&' : '?';
    const dRes = await fetchWithTimeout(`${site.api}${sep}ac=detail&ids=${encodeURIComponent(vid)}`, { timeoutMs: 7000 });
    baseResult.detailMs = dRes.ms;
    if (!dRes.resp.ok) return { ...baseResult, message: `详情 HTTP ${dRes.resp.status}` };
    const dJson = JSON.parse(await dRes.resp.text());
    const item = (Array.isArray(dJson.list) && dJson.list[0]) || {};
    const pf = String(item.vod_play_from || '');
    const pu = String(item.vod_play_url || '');
    baseResult.playFrom = pf;

    let m3u8Url = '';
    const pfList = pf.split('$$$');
    const puList = pu.split('$$$');
    for (let i = 0; i < puList.length; i++) {
      for (const ep of puList[i].split('#')) {
        const link = ep.includes('$') ? ep.slice(ep.lastIndexOf('$') + 1).trim() : ep.trim();
        if (/\.m3u8(\?|$)/i.test(link) || link.toLowerCase().includes('.m3u8')) {
          m3u8Url = link;
          break;
        }
      }
      if (m3u8Url) break;
    }

    if (!m3u8Url) {
      return {
        ...baseResult,
        status: ms > 3000 ? 'slow' : 'healthy',
        message: '接口正常（非直链 m3u8，需嗅探）'
      };
    }

    const mRes = await fetchWithTimeout(m3u8Url, { timeoutMs: 6000 });
    baseResult.m3u8Ms = mRes.ms;
    if (!mRes.resp.ok) return { ...baseResult, status: 'dead', message: `m3u8 HTTP ${mRes.resp.status}` };
    let mText = await mRes.resp.text();
    if (!mText.includes('#EXTM3U')) return { ...baseResult, status: 'dead', message: 'm3u8 内容无效' };

    // Resolve nested playlist to first TS segment and measure throughput (up to 256 KB)
    let baseUrl = m3u8Url;
    let lines = mText.split(/\r?\n/).map(l => l.trim()).filter(l => l && !l.startsWith('#'));
    if (lines.length && lines[0].toLowerCase().includes('.m3u8')) {
      const subUrl = new URL(lines[0], baseUrl).toString();
      const subRes = await fetchWithTimeout(subUrl, { timeoutMs: 6000 });
      if (subRes.resp.ok) {
        mText = await subRes.resp.text();
        baseUrl = subUrl;
        lines = mText.split(/\r?\n/).map(l => l.trim()).filter(l => l && !l.startsWith('#'));
      }
    }

    if (lines.length) {
      const tsUrl = new URL(lines[0], baseUrl).toString();
      const t0 = performance.now();
      const tsRes = await fetchWithTimeout(tsUrl, {
        timeoutMs: 7000,
        headers: { Range: 'bytes=0-262143' }
      });
      if (tsRes.resp.ok) {
        const buf = await tsRes.resp.arrayBuffer();
        const elapsedSec = Math.max(0.05, (performance.now() - t0) / 1000);
        baseResult.tsSpeedKbps = Math.round((buf.byteLength / 1024) / elapsedSec);
      }
    }

    const totalMs = (baseResult.listMs || 0) + (baseResult.detailMs || 0) + (baseResult.m3u8Ms || 0);
    const isSlow = totalMs > 6000 || (baseResult.tsSpeedKbps != null && baseResult.tsSpeedKbps < 60);
    return {
      ...baseResult,
      status: isSlow ? 'slow' : 'healthy',
      message: `直链可用 (${baseResult.tsSpeedKbps != null ? `${baseResult.tsSpeedKbps} KB/s` : `m3u8 ${baseResult.m3u8Ms}ms`})`
    };
  } catch (err) {
    return {
      ...baseResult,
      status: 'dead',
      message: err.name === 'AbortError' ? '请求超时' : `异常: ${err.message}`
    };
  }
}

async function probeLiveSource(live) {
  const checkedAt = Date.now();
  if (!live.url || !/^https?:\/\//i.test(live.url)) {
    return { checkedAt, status: 'dead', latencyMs: null, channelCount: 0, message: '无效地址' };
  }
  try {
    const { resp, ms } = await fetchWithTimeout(live.url, {
      timeoutMs: 8000,
      headers: live.ua ? { 'User-Agent': live.ua } : {}
    });
    if (!resp.ok) return { checkedAt, status: 'dead', latencyMs: ms, channelCount: 0, message: `HTTP ${resp.status}` };
    const text = await resp.text();
    const trimmed = text.trim();
    if (!trimmed || trimmed.startsWith('<!DOCTYPE') || trimmed.startsWith('<html')) {
      return { checkedAt, status: 'dead', latencyMs: ms, channelCount: 0, message: '返回 HTML 页面而非直播源' };
    }
    const extinfCount = (text.match(/#EXTINF/g) || []).length;
    const genreCount = (text.match(/,#genre#/g) || []).length;
    const httpCount = (text.match(/https?:\/\/[^\s,]+/g) || []).length;
    const channelCount = extinfCount || Math.max(0, httpCount - genreCount);
    if (channelCount === 0) {
      return { checkedAt, status: 'dead', latencyMs: ms, channelCount: 0, message: '未解析到直播流地址' };
    }
    return {
      checkedAt,
      status: ms > 4000 ? 'slow' : 'healthy',
      latencyMs: ms,
      channelCount,
      message: `可用 · 约 ${channelCount} 条流`
    };
  } catch (err) {
    return {
      checkedAt,
      status: 'dead',
      latencyMs: null,
      channelCount: 0,
      message: err.name === 'AbortError' ? '连接超时 (>8s)' : `异常: ${err.message}`
    };
  }
}

async function mapConcurrent(items, limit, worker) {
  const results = new Array(items.length);
  let cursor = 0;
  const runners = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (true) {
      const idx = cursor++;
      if (idx >= items.length) break;
      results[idx] = await worker(items[idx], idx);
    }
  });
  await Promise.all(runners);
  return results;
}

function getBaseUrl(req) {
  if (process.env.PUBLIC_BASE_URL) return process.env.PUBLIC_BASE_URL.replace(/\/+$/, '');
  const proto = req.headers['x-forwarded-proto'] || 'http';
  const host = req.headers['x-forwarded-host'] || req.headers.host || `127.0.0.1:${PORT}`;
  return `${proto}://${host}`;
}

function sanitizeVodInput(body, existing = null) {
  const key = String(body.key ?? existing?.key ?? body.name ?? '').trim();
  const name = String(body.name ?? existing?.name ?? key).trim();
  const api = String(body.api ?? existing?.api ?? '').trim();
  if (!name || !api) throw new Error('源名称和 API 地址不能为空');
  let categories = existing?.categories || [];
  if (body.categories !== undefined) {
    if (Array.isArray(body.categories)) {
      categories = body.categories.map(s => String(s).trim()).filter(Boolean);
    } else if (typeof body.categories === 'string') {
      categories = body.categories.split(/[,，\n]/).map(s => s.trim()).filter(Boolean);
    }
  }
  return {
    id: existing?.id || createId('vod'),
    key: key || name,
    name,
    type: Number.isFinite(Number(body.type)) ? Number(body.type) : (existing?.type ?? 1),
    api,
    ext: body.ext !== undefined ? String(body.ext) : (existing?.ext || ''),
    playUrl: body.playUrl !== undefined ? String(body.playUrl) : (existing?.playUrl || ''),
    searchable: body.searchable !== undefined ? (body.searchable ? 1 : 0) : (existing?.searchable ?? 1),
    quickSearch: body.quickSearch !== undefined ? (body.quickSearch ? 1 : 0) : (existing?.quickSearch ?? 1),
    changeable: body.changeable !== undefined ? (body.changeable ? 1 : 0) : (existing?.changeable ?? 1),
    categories,
    style: body.style && typeof body.style === 'object' ? body.style : (existing?.style || { type: 'rect', ratio: 1.33 }),
    enabled: body.enabled !== undefined ? Boolean(body.enabled) : (existing?.enabled ?? true),
    sensitive: body.sensitive !== undefined ? Boolean(body.sensitive) : (existing?.sensitive ?? false),
    note: body.note !== undefined ? String(body.note).trim() : (existing?.note || ''),
    lastProbe: existing?.lastProbe || null
  };
}

function sanitizeLiveInput(body, existing = null) {
  const name = String(body.name ?? existing?.name ?? '').trim();
  const url = String(body.url ?? existing?.url ?? '').trim();
  if (!name || !url) throw new Error('直播源名称和地址不能为空');
  let mirrors = existing?.mirrors || [];
  if (body.mirrors !== undefined) {
    if (Array.isArray(body.mirrors)) mirrors = body.mirrors.map(s => String(s).trim()).filter(Boolean);
    else if (typeof body.mirrors === 'string') mirrors = body.mirrors.split(/[\n,]/).map(s => s.trim()).filter(Boolean);
  }
  return {
    id: existing?.id || createId('live'),
    name,
    url,
    mirrors,
    ua: body.ua !== undefined ? String(body.ua).trim() : (existing?.ua || ''),
    epg: body.epg !== undefined ? String(body.epg).trim() : (existing?.epg || ''),
    enabled: body.enabled !== undefined ? Boolean(body.enabled) : (existing?.enabled ?? true),
    note: body.note !== undefined ? String(body.note).trim() : (existing?.note || ''),
    lastProbe: existing?.lastProbe || null
  };
}

function publicAdminState(req) {
  const baseUrl = getBaseUrl(req);
  return {
    version: store.version,
    vodVersion: store.vodVersion,
    liveVersion: store.liveVersion,
    updatedAt: store.updatedAt,
    defaultHome: store.defaultHome,
    defaultLive: store.defaultLive,
    endpoints: {
      base: baseUrl,
      manifest: `${baseUrl}/api/sub/manifest.json`,
      vod: `${baseUrl}/api/sub/vod.json`,
      live: `${baseUrl}/api/sub/live.json`
    },
    vodSites: store.vodSites,
    liveSources: store.liveSources,
    parses: store.parses,
    rules: store.rules,
    history: (store.history || []).map(h => ({
      version: h.version,
      vodVersion: h.vodVersion,
      liveVersion: h.liveVersion,
      updatedAt: h.updatedAt,
      reason: h.reason,
      defaultHome: h.defaultHome,
      vodCount: (h.vodSites || []).filter(s => s.enabled).length,
      liveCount: (h.liveSources || []).filter(l => l.enabled).length
    }))
  };
}

const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon'
};

function serveStatic(req, res, pathname) {
  const rel = pathname === '/' ? '/index.html' : pathname;
  const safePath = path.normalize(rel).replace(/^(\.\.[/\\])+/, '');
  const fullPath = path.join(PUBLIC_DIR, safePath);
  if (!fullPath.startsWith(PUBLIC_DIR) || !fs.existsSync(fullPath) || fs.statSync(fullPath).isDirectory()) {
    res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Not Found');
    return;
  }
  const ext = path.extname(fullPath);
  res.writeHead(200, {
    'Content-Type': MIME_TYPES[ext] || 'application/octet-stream',
    'Cache-Control': 'no-cache'
  });
  fs.createReadStream(fullPath).pipe(res);
}

store = loadStore();

const server = http.createServer(async (req, res) => {
  try {
    if (req.method === 'OPTIONS') {
      res.writeHead(204, {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET, POST, PUT, DELETE, OPTIONS',
        'Access-Control-Allow-Headers': 'Content-Type, Authorization, If-None-Match'
      });
      res.end();
      return;
    }

    const urlObj = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
    const pathname = urlObj.pathname;

    // Health check
    if (req.method === 'GET' && pathname === '/healthz') {
      return sendJson(res, 200, { ok: true, version: store.version, updatedAt: store.updatedAt });
    }

    // Public Subscription Endpoints
    if (req.method === 'GET' && pathname === '/api/sub/manifest.json') {
      const base = getBaseUrl(req);
      return sendPublicCachedJson(req, res, {
        version: store.version,
        vodVersion: store.vodVersion,
        liveVersion: store.liveVersion,
        updatedAt: store.updatedAt,
        defaultHome: store.defaultHome,
        defaultLive: store.defaultLive,
        vodCount: store.vodSites.filter(s => s.enabled && !s.sensitive).length,
        liveCount: store.liveSources.filter(l => l.enabled).length,
        vodUrl: `${base}/api/sub/vod.json`,
        liveUrl: `${base}/api/sub/live.json`
      });
    }

    if (req.method === 'GET' && (pathname === '/api/sub/vod.json' || pathname === '/vod.json')) {
      return sendPublicCachedJson(req, res, buildPublicVodPayload());
    }

    if (req.method === 'GET' && (pathname === '/api/sub/live.json' || pathname === '/live.json')) {
      return sendPublicCachedJson(req, res, buildPublicLivePayload());
    }

    // Auth Endpoints
    if (req.method === 'POST' && pathname === '/api/admin/login') {
      const body = await readBody(req);
      const username = String(body.username || '').trim();
      const password = String(body.password || '');
      if (username !== store.admin.username || !verifyPassword(password, store.admin.passwordHash)) {
        return sendJson(res, 401, { error: '用户名或密码错误' });
      }
      const token = signToken(username);
      return sendJson(res, 200, { ok: true, username, token }, {
        'Set-Cookie': `${SESSION_COOKIE}=${encodeURIComponent(token)}; Path=/; HttpOnly; SameSite=Lax; Max-Age=${Math.floor(SESSION_TTL_MS / 1000)}`
      });
    }

    if (req.method === 'POST' && pathname === '/api/admin/logout') {
      return sendJson(res, 200, { ok: true }, {
        'Set-Cookie': `${SESSION_COOKIE}=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0`
      });
    }

    if (req.method === 'GET' && pathname === '/api/admin/me') {
      const user = getAuthUser(req);
      return sendJson(res, 200, { authenticated: Boolean(user), username: user || null });
    }

    // Protected Admin APIs
    if (pathname.startsWith('/api/admin/')) {
      const user = getAuthUser(req);
      if (!user) return sendJson(res, 401, { error: '请先登录管理后台' });

      if (req.method === 'GET' && pathname === '/api/admin/state') {
        return sendJson(res, 200, publicAdminState(req));
      }

      if (req.method === 'POST' && pathname === '/api/admin/password') {
        const body = await readBody(req);
        if (!verifyPassword(body.currentPassword || '', store.admin.passwordHash)) {
          return sendJson(res, 400, { error: '原密码不正确' });
        }
        const next = String(body.newPassword || '').trim();
        if (next.length < 6) return sendJson(res, 400, { error: '新密码至少需要 6 位' });
        store.admin.passwordHash = hashPassword(next);
        writeStoreAtomic(store);
        return sendJson(res, 200, { ok: true });
      }

      // VOD CRUD
      if (req.method === 'POST' && pathname === '/api/admin/vod') {
        const body = await readBody(req);
        const site = sanitizeVodInput(body);
        if (store.vodSites.some(s => s.key === site.key)) {
          site.key = `${site.key}_${Date.now().toString().slice(-4)}`;
        }
        if (body.prepend) store.vodSites.unshift(site);
        else store.vodSites.push(site);
        commitChange({ vodChanged: true, reason: `新增点播源: ${site.name}` });
        return sendJson(res, 200, { ok: true, site, state: publicAdminState(req) });
      }

      if (req.method === 'PUT' && pathname.startsWith('/api/admin/vod/')) {
        const id = decodeURIComponent(pathname.slice('/api/admin/vod/'.length));
        const idx = store.vodSites.findIndex(s => s.id === id);
        if (idx < 0) return sendJson(res, 404, { error: '未找到该点播源' });
        const body = await readBody(req);
        const oldKey = store.vodSites[idx].key;
        const updated = sanitizeVodInput(body, store.vodSites[idx]);
        store.vodSites[idx] = updated;
        if (store.defaultHome === oldKey) store.defaultHome = updated.key;
        commitChange({ vodChanged: true, reason: `修改点播源: ${updated.name}` });
        return sendJson(res, 200, { ok: true, site: updated, state: publicAdminState(req) });
      }

      if (req.method === 'DELETE' && pathname.startsWith('/api/admin/vod/')) {
        const id = decodeURIComponent(pathname.slice('/api/admin/vod/'.length));
        const target = store.vodSites.find(s => s.id === id);
        if (!target) return sendJson(res, 404, { error: '未找到该点播源' });
        store.vodSites = store.vodSites.filter(s => s.id !== id);
        commitChange({ vodChanged: true, reason: `删除点播源: ${target.name}` });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/vod/reorder') {
        const body = await readBody(req);
        const ids = Array.isArray(body.ids) ? body.ids : [];
        const byId = new Map(store.vodSites.map(s => [s.id, s]));
        const next = [];
        for (const id of ids) {
          if (byId.has(id)) {
            next.push(byId.get(id));
            byId.delete(id);
          }
        }
        for (const rest of byId.values()) next.push(rest);
        store.vodSites = next;
        commitChange({ vodChanged: true, reason: '调整点播源排序' });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/vod/default') {
        const body = await readBody(req);
        const target = store.vodSites.find(s => s.id === body.id || s.key === body.key);
        if (!target) return sendJson(res, 404, { error: '未找到该点播源' });
        target.enabled = true;
        store.defaultHome = target.key;
        commitChange({ vodChanged: true, reason: `设默认点播源: ${target.name}` });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/vod/import') {
        const body = await readBody(req);
        let raw = body.payload;
        if (typeof raw === 'string') raw = JSON.parse(raw);
        const list = Array.isArray(raw) ? raw : (Array.isArray(raw?.sites) ? raw.sites : []);
        if (!list.length) return sendJson(res, 400, { error: '未识别到有效的 sites 数组' });
        const replace = Boolean(body.replace);
        const imported = [];
        for (const item of list) {
          if (!item || !item.api || Number(item.type) === 3) continue; // x86_64 Z10 BOX skips ARM type=3 spider JARs
          const s = sanitizeVodInput({
            key: item.key || item.name,
            name: item.name || item.key,
            type: item.type ?? 1,
            api: item.api,
            ext: typeof item.ext === 'string' ? item.ext : (item.ext ? JSON.stringify(item.ext) : ''),
            playUrl: item.playUrl || '',
            searchable: item.searchable ?? 1,
            quickSearch: item.quickSearch ?? 1,
            changeable: item.changeable ?? 1,
            categories: Array.isArray(item.categories) ? item.categories : [],
            style: item.style,
            enabled: true,
            sensitive: SENSITIVE_KEYS.has(String(item.key || '')),
            note: '导入源'
          });
          imported.push(s);
        }
        if (!imported.length) return sendJson(res, 400, { error: '没有可导入的直连源（已自动过滤 x86_64 不兼容的 type=3 爬虫）' });
        if (replace) {
          store.vodSites = imported;
        } else {
          const existingApis = new Set(store.vodSites.map(s => s.api));
          for (const s of imported) {
            if (!existingApis.has(s.api)) {
              store.vodSites.push(s);
              existingApis.add(s.api);
            }
          }
        }
        commitChange({ vodChanged: true, reason: `导入 ${imported.length} 个点播源` });
        return sendJson(res, 200, { ok: true, importedCount: imported.length, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/vod/probe') {
        const body = await readBody(req);
        const targetIds = Array.isArray(body.ids) && body.ids.length ? new Set(body.ids) : null;
        const targets = store.vodSites.filter(s => !targetIds || targetIds.has(s.id));
        const probeResults = await mapConcurrent(targets, 6, async site => {
          const r = await probeVodSite(site);
          site.lastProbe = r;
          return { id: site.id, name: site.name, ...r };
        });
        writeStoreAtomic(store);
        return sendJson(res, 200, { ok: true, results: probeResults, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/vod/disable-dead') {
        let count = 0;
        for (const s of store.vodSites) {
          if (s.enabled && s.lastProbe && s.lastProbe.status === 'dead') {
            s.enabled = false;
            count++;
          }
        }
        if (count > 0) commitChange({ vodChanged: true, reason: `自动停用 ${count} 个失效点播源` });
        return sendJson(res, 200, { ok: true, disabledCount: count, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/vod/sort-by-speed') {
        const score = s => {
          if (s.sensitive) return 999999;
          if (!s.enabled) return 500000;
          const p = s.lastProbe;
          if (!p) return 200000;
          if (p.status === 'dead') return 400000;
          const lat = (p.listMs || 3000) + (p.detailMs || 3000) + (p.m3u8Ms || 2000);
          const speedBonus = p.tsSpeedKbps ? Math.min(2500, p.tsSpeedKbps * 2) : 0;
          return (p.status === 'slow' ? 50000 : 0) + Math.max(100, lat - speedBonus);
        };
        store.vodSites.sort((a, b) => score(a) - score(b));
        const best = store.vodSites.find(s => s.enabled && !s.sensitive && s.lastProbe?.status === 'healthy')
          || store.vodSites.find(s => s.enabled && !s.sensitive);
        if (best) store.defaultHome = best.key;
        commitChange({ vodChanged: true, reason: '按实测速度重排点播源' });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      // LIVE CRUD
      if (req.method === 'POST' && pathname === '/api/admin/live') {
        const body = await readBody(req);
        const live = sanitizeLiveInput(body);
        store.liveSources.push(live);
        commitChange({ liveChanged: true, reason: `新增直播源: ${live.name}` });
        return sendJson(res, 200, { ok: true, live, state: publicAdminState(req) });
      }

      if (req.method === 'PUT' && pathname.startsWith('/api/admin/live/')) {
        const id = decodeURIComponent(pathname.slice('/api/admin/live/'.length));
        const idx = store.liveSources.findIndex(l => l.id === id);
        if (idx < 0) return sendJson(res, 404, { error: '未找到该直播源' });
        const body = await readBody(req);
        const oldName = store.liveSources[idx].name;
        const updated = sanitizeLiveInput(body, store.liveSources[idx]);
        store.liveSources[idx] = updated;
        if (store.defaultLive === oldName) store.defaultLive = updated.name;
        commitChange({ liveChanged: true, reason: `修改直播源: ${updated.name}` });
        return sendJson(res, 200, { ok: true, live: updated, state: publicAdminState(req) });
      }

      if (req.method === 'DELETE' && pathname.startsWith('/api/admin/live/')) {
        const id = decodeURIComponent(pathname.slice('/api/admin/live/'.length));
        const target = store.liveSources.find(l => l.id === id);
        if (!target) return sendJson(res, 404, { error: '未找到该直播源' });
        store.liveSources = store.liveSources.filter(l => l.id !== id);
        commitChange({ liveChanged: true, reason: `删除直播源: ${target.name}` });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/live/reorder') {
        const body = await readBody(req);
        const ids = Array.isArray(body.ids) ? body.ids : [];
        const byId = new Map(store.liveSources.map(l => [l.id, l]));
        const next = [];
        for (const id of ids) {
          if (byId.has(id)) {
            next.push(byId.get(id));
            byId.delete(id);
          }
        }
        for (const rest of byId.values()) next.push(rest);
        store.liveSources = next;
        commitChange({ liveChanged: true, reason: '调整直播源排序' });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/live/default') {
        const body = await readBody(req);
        const target = store.liveSources.find(l => l.id === body.id || l.name === body.name);
        if (!target) return sendJson(res, 404, { error: '未找到该直播源' });
        target.enabled = true;
        store.defaultLive = target.name;
        commitChange({ liveChanged: true, reason: `设默认直播源: ${target.name}` });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      if (req.method === 'POST' && pathname === '/api/admin/live/probe') {
        const body = await readBody(req);
        const targetIds = Array.isArray(body.ids) && body.ids.length ? new Set(body.ids) : null;
        const targets = store.liveSources.filter(l => !targetIds || targetIds.has(l.id));
        const results = await mapConcurrent(targets, 4, async live => {
          const r = await probeLiveSource(live);
          live.lastProbe = r;
          return { id: live.id, name: live.name, ...r };
        });
        writeStoreAtomic(store);
        return sendJson(res, 200, { ok: true, results, state: publicAdminState(req) });
      }

      // Parses & Rules
      if (req.method === 'PUT' && pathname === '/api/admin/extras') {
        const body = await readBody(req);
        if (body.parses !== undefined) {
          if (!Array.isArray(body.parses)) return sendJson(res, 400, { error: 'parses 必须是数组' });
          store.parses = body.parses;
        }
        if (body.rules !== undefined) {
          if (!Array.isArray(body.rules)) return sendJson(res, 400, { error: 'rules 必须是数组' });
          store.rules = body.rules;
        }
        commitChange({ vodChanged: true, reason: '更新解析与去广告规则' });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      // Rollback
      if (req.method === 'POST' && pathname.startsWith('/api/admin/rollback/')) {
        const ver = Number(pathname.slice('/api/admin/rollback/'.length));
        const snap = (store.history || []).find(h => h.version === ver);
        if (!snap) return sendJson(res, 404, { error: `未找到历史版本 v${ver}` });
        snapshotCurrent(`回滚至 v${ver} 前自动备份`);
        store.vodSites = structuredClone(snap.vodSites);
        store.liveSources = structuredClone(snap.liveSources);
        store.parses = structuredClone(snap.parses);
        store.rules = structuredClone(snap.rules);
        store.defaultHome = snap.defaultHome;
        store.defaultLive = snap.defaultLive;
        commitChange({ vodChanged: true, liveChanged: true, reason: `回滚到 v${ver}`, saveSnapshot: false });
        return sendJson(res, 200, { ok: true, state: publicAdminState(req) });
      }

      return sendJson(res, 404, { error: '接口不存在' });
    }

    // Static Web Console
    return serveStatic(req, res, pathname);
  } catch (err) {
    console.error('[Error]', req.method, req.url, err);
    return sendJson(res, 400, { error: err.message || '请求处理失败' });
  }
});

server.listen(PORT, HOST, () => {
  console.log(`Z10 BOX Subscription Manager listening on http://${HOST}:${PORT}`);
  console.log(`Data store: ${STORE_PATH}`);
  console.log(`Default admin user: ${store.admin.username}`);
});
