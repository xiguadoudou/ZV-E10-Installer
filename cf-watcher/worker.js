const UPSTREAM_ATOM_URL = "https://github.com/nolan2628/ZVE10-Plugin/releases.atom";
const TARGET_REPO = "xiguadoudou/ZV-E10-Installer";
const TARGET_MANIFEST_URL = `https://raw.githubusercontent.com/${TARGET_REPO}/main/manifest.json`;
const DISPATCH_URL = `https://api.github.com/repos/${TARGET_REPO}/dispatches`;
const USER_AGENT = "zve10-cf-watcher/1.0";

function parseLatestEntry(xml) {
  const entryMatch = xml.match(/<entry>([\s\S]*?)<\/entry>/i);
  if (!entryMatch) return null;
  const entry = entryMatch[1];
  const tagMatch = entry.match(/\/releases\/tag\/([^"<\s]+)/i);
  if (!tagMatch) return null;
  const updatedMatch = entry.match(/<updated>([^<]+)<\/updated>/i);
  return {
    tag: decodeURIComponent(tagMatch[1].trim()),
    updated: updatedMatch ? updatedMatch[1].trim() : "",
  };
}

async function readKnownTag(env) {
  if (env.STATE_KV) {
    const saved = await env.STATE_KV.get("last_dispatched_tag");
    if (saved) return saved;
  }
  try {
    const res = await fetch(TARGET_MANIFEST_URL, {
      headers: { "User-Agent": USER_AGENT },
    });
    if (res.ok) {
      const data = await res.json();
      if (data && typeof data.latest_observed_plugin === "string" && data.latest_observed_plugin) {
        return data.latest_observed_plugin;
      }
    }
  } catch (_) {
    // ignore manifest fallback failure
  }
  return "";
}

async function checkAndDispatch(env) {
  const headers = { "User-Agent": USER_AGENT };
  const savedEtag = env.STATE_KV ? await env.STATE_KV.get("atom_etag") : null;
  if (savedEtag) headers["If-None-Match"] = savedEtag;

  const atomRes = await fetch(UPSTREAM_ATOM_URL, { headers });
  if (atomRes.status === 304) {
    return { status: "not_modified" };
  }
  if (!atomRes.ok) {
    throw new Error(`Failed to fetch upstream releases.atom: HTTP ${atomRes.status}`);
  }

  const xml = await atomRes.text();
  const latest = parseLatestEntry(xml);
  if (!latest) {
    throw new Error("Could not parse latest release entry from releases.atom");
  }

  const etag = atomRes.headers.get("etag");
  const knownTag = await readKnownTag(env);

  if (latest.tag === knownTag) {
    if (env.STATE_KV) {
      await env.STATE_KV.put("last_dispatched_tag", latest.tag);
      if (etag) await env.STATE_KV.put("atom_etag", etag);
    }
    return { status: "up_to_date", tag: latest.tag };
  }

  if (!env.GH_TOKEN) {
    throw new Error("Missing GH_TOKEN secret in Cloudflare Worker");
  }

  const dispatchRes = await fetch(DISPATCH_URL, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${env.GH_TOKEN}`,
      Accept: "application/vnd.github+json",
      "Content-Type": "application/json",
      "User-Agent": USER_AGENT,
      "X-GitHub-Api-Version": "2022-11-28",
    },
    body: JSON.stringify({
      event_type: "upstream-release",
      client_payload: {
        tag: latest.tag,
        previous_tag: knownTag || null,
        updated: latest.updated,
      },
    }),
  });

  if (dispatchRes.status !== 204) {
    const body = await dispatchRes.text();
    throw new Error(`GitHub repository_dispatch failed: HTTP ${dispatchRes.status} ${body}`);
  }

  if (env.STATE_KV) {
    await env.STATE_KV.put("last_dispatched_tag", latest.tag);
    if (etag) await env.STATE_KV.put("atom_etag", etag);
  }

  return {
    status: "dispatched",
    previous_tag: knownTag || null,
    tag: latest.tag,
    updated: latest.updated,
  };
}

export default {
  async scheduled(_controller, env, ctx) {
    ctx.waitUntil(
      checkAndDispatch(env).then((res) => console.log("zve10-cf-watcher:", JSON.stringify(res)))
    );
  },

  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/") {
      const lastTag = env.STATE_KV ? await env.STATE_KV.get("last_dispatched_tag") : null;
      return Response.json({
        ok: true,
        upstream: "nolan2628/ZVE10-Plugin",
        target: TARGET_REPO,
        last_dispatched_tag: lastTag,
      });
    }
    return new Response("Not Found", { status: 404 });
  },
};
