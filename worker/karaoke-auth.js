// karaoke-auth — token-exchange relay for the Karaoke YouTube TV app.
// The TV app does the OAuth device flow (google.com/device) with NO secret on
// the device: it calls Google's device/code directly, then asks THIS worker to
// do the token exchange / refresh. The client secret lives ONLY as an
// encrypted Worker secret (GOOGLE_CLIENT_SECRET), never in the app, repo or chat.
// Client ID below is public-safe (it is meant to be embedded in clients).

const CLIENT_ID = '356196218257-ibrhnp7e1c93l641g6g0um3h0ncdrgdr.apps.googleusercontent.com';
const TOKEN_URL = 'https://oauth2.googleapis.com/token';

async function googleToken(params) {
  const body = new URLSearchParams(params);
  const r = await fetch(TOKEN_URL, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body,
  });
  const text = await r.text();
  return new Response(text, {
    status: r.status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function json(obj, status) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (request.method === 'GET' && (url.pathname === '/' || url.pathname === '/health')) {
      return json({
        ok: true,
        service: 'karaoke-auth',
        secret_configured: Boolean(env.GOOGLE_CLIENT_SECRET),
      }, 200);
    }

    if (request.method !== 'POST') {
      return json({ error: 'method_not_allowed' }, 405);
    }

    let data = {};
    try {
      data = await request.json();
    } catch {
      return json({ error: 'invalid_request', error_description: 'bad json' }, 400);
    }

    if (!env.GOOGLE_CLIENT_SECRET) {
      return json({ error: 'server_error', error_description: 'client secret not configured' }, 500);
    }

    if (url.pathname === '/exchange') {
      if (!data.device_code) {
        return json({ error: 'invalid_request', error_description: 'missing device_code' }, 400);
      }
      return googleToken({
        client_id: CLIENT_ID,
        client_secret: env.GOOGLE_CLIENT_SECRET,
        device_code: data.device_code,
        grant_type: 'urn:ietf:params:oauth:grant-type:device_code',
      });
    }

    if (url.pathname === '/refresh') {
      if (!data.refresh_token) {
        return json({ error: 'invalid_request', error_description: 'missing refresh_token' }, 400);
      }
      return googleToken({
        client_id: CLIENT_ID,
        client_secret: env.GOOGLE_CLIENT_SECRET,
        refresh_token: data.refresh_token,
        grant_type: 'refresh_token',
      });
    }

    return json({ error: 'not_found' }, 404);
  },
};
