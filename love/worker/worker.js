// قلبين push relay. The app sends it the other phone's push address; it signs a VAPID token and
// asks Apple/Google to wake that phone. No message text ever passes through here: the push is empty
// and the phone shows a generic "new message" notification.
const ORIGIN = 'https://oussamaea99.github.io';
const HOSTS = [/(^|\.)fcm\.googleapis\.com$/, /(^|\.)push\.apple\.com$/, /(^|\.)push\.services\.mozilla\.com$/, /(^|\.)notify\.windows\.com$/];
const cors = { 'Access-Control-Allow-Origin': ORIGIN, 'Access-Control-Allow-Methods': 'POST', 'Access-Control-Allow-Headers': 'Content-Type' };
const b64u = b => btoa(String.fromCharCode(...new Uint8Array(b))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const txt = s => b64u(new TextEncoder().encode(s));

async function vapid(env, aud) {
  const key = await crypto.subtle.importKey('jwk',
    { kty: 'EC', crv: 'P-256', x: env.VAPID_X, y: env.VAPID_Y, d: env.VAPID_D, ext: true },
    { name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign']);
  const head = txt(JSON.stringify({ typ: 'JWT', alg: 'ES256' }));
  const body = txt(JSON.stringify({ aud, exp: Math.floor(Date.now() / 1000) + 12 * 3600, sub: 'https://oussamaea99.github.io/love/' }));
  const sig = await crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, key, new TextEncoder().encode(head + '.' + body));
  return head + '.' + body + '.' + b64u(sig);
}

export default {
  async fetch(req, env) {
    if (req.method === 'OPTIONS') return new Response(null, { headers: cors });
    if (req.method !== 'POST' || req.headers.get('Origin') !== ORIGIN) return new Response('no', { status: 403 });
    let u;
    try { u = new URL((await req.json()).endpoint); } catch { return new Response('bad', { status: 400, headers: cors }); }
    if (u.protocol !== 'https:' || !HOSTS.some(h => h.test(u.hostname))) return new Response('bad', { status: 400, headers: cors });
    const jwt = await vapid(env, u.origin);
    const r = await fetch(u, { method: 'POST', headers: {
      Authorization: `vapid t=${jwt}, k=${env.VAPID_PUBLIC}`, TTL: '86400', Urgency: 'high', 'Content-Length': '0' } });
    return new Response(String(r.status), { status: 200, headers: cors });
  }
};
