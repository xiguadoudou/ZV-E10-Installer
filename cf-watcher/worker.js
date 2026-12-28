const UPSTREAM_PLUGIN_ATOM = "https://github.com/nolan2628/ZVE10-Plugin/releases.atom";
const UPSTREAM_SHARE_ATOM = "https://github.com/nolan2628/ZVP-Share/commits/main.atom";
const TARGET_REPO = "xiguadoudou/ZV-E10-Installer";
const TARGET_MANIFEST_URL = `https://raw.githubusercontent.com/${TARGET_REPO}/main/manifest.json`;
const DISPATCH_URL = `https://api.github.com/repos/${TARGET_REPO}/dispatches`;
const USER_AGENT = "zve10-cf-watcher/1.1";

function parseLatestTag(xml) {
  const entryMatch = xml.match(/<entry>([\s\S]*?)<\/entry>/i);
  if (!entryMatch) return null;
  const entry = entryMatch[1];
  const tagMatch = entry.match(/\/releases\/tag\/([^"<\s]+)/i);
  if (!tagMatch) return null;
  const updatedMatch = entry.match(/<updated>([^<]+)<\/updated>/i);
  return {
    value: decodeURIComponent(tagMatch[1].trim()),
    updated: updatedMatch ? updatedMatch[1].trim() : "",
  };
}

function parseLatestCommit(xml) {
  const entryMatch = xml.match(/<entry>([\s\S]*?)<\/entry>/i);
  if (!entryMatch) return null;
  const entry = entryMatch[1];
  const shaMatch = entry.match(/\/commit\/([0-9a-f]{7,40})/i);
  if (!shaMatch) return null;
  const updatedMatch = entry.match(/<updated>([^<]+)<\/updated>/i);
  return {
    value: shaMatch[1].toLowerCase(),
    updated: updatedMatch ? updatedMatch[1].trim() : "",
  };
}

async function readKnownTag(env) {
  if (env.STATE_KV) {
    const saved = await env.STATE_KV.get("last_dispatched_tag");
    if (saved) return saved;
  }
  try {
    const res = await fetch(TARGET_MANIFEST_URL, { headers: { "User-Agent": USER_AGENT } });
    if (res.ok) {
      const data = await res.json();
      if (data && typeof data.latest_observed_plugin === "string" && data.latest_observed_plugin) {
        return data.latest_observed_plugin;
      }
    }
  } catch (_) {}
  return "";
}

async function dispatchSync(env, payload) {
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
      client_payload: payload,
    }),
  });
  if (dispatchRes.status !== 204) {
    const body = await dispatchRes.text();
    throw new Error(`GitHub repository_dispatch failed: HTTP ${dispatchRes.status} ${body}`);
  }
}

async function checkFeed(env, url, etagKey, parser) {
  const headers = { "User-Agent": USER_AGENT };
  const savedEtag = env.STATE_KV ? await env.STATE_KV.get(etagKey) : null;
  if (savedEtag) headers["If-None-Match"] = savedEtag;

  const res = await fetch(url, { headers });
  if (res.status === 304) return { modified: false };
  if (!res.ok) throw new Error(`Failed to fetch ${url}: HTTP ${res.status}`);

  const xml = await res.text();
  const latest = parser(xml);
  if (!latest) throw new Error(`Could not parse latest entry from ${url}`);
  return { modified: true, latest, etag: res.headers.get("etag") };
}

async function checkAndDispatch(env) {
  const results = {};
  let shouldDispatch = false;
  const payload = {};

  // 1. Check ZVE10-Plugin releases
  const pluginCheck = await checkFeed(env, UPSTREAM_PLUGIN_ATOM, "atom_etag", parseLatestTag);
  if (pluginCheck.modified) {
    const knownTag = await readKnownTag(env);
    if (pluginCheck.latest.value !== knownTag) {
      shouldDispatch = true;
      payload.tag = pluginCheck.latest.value;
      payload.previous_tag = knownTag || null;
      results.plugin = { changed: true, tag: pluginCheck.latest.value };
    } else {
      results.plugin = { changed: false, tag: pluginCheck.latest.value };
    }
  } else {
    results.plugin = { not_modified: true };
  }

  // 2. Check ZVP-Share main branch commits (poses & community looks)
  const shareCheck = await checkFeed(env, UPSTREAM_SHARE_ATOM, "share_atom_etag", parseLatestCommit);
  if (shareCheck.modified) {
    const knownSha = env.STATE_KV ? (await env.STATE_KV.get("last_share_commit")) || "" : "";
    if (shareCheck.latest.value !== knownSha) {
      shouldDispatch = true;
      payload.share_commit = shareCheck.latest.value;
      results.share = { changed: true, commit: shareCheck.latest.value };
    } else {
      results.share = { changed: false, commit: shareCheck.latest.value };
    }
  } else {
    results.share = { not_modified: true };
  }

  if (shouldDispatch) {
    await dispatchSync(env, payload);
  }

  if (env.STATE_KV) {
    if (pluginCheck.modified) {
      await env.STATE_KV.put("last_dispatched_tag", pluginCheck.latest.value);
      if (pluginCheck.etag) await env.STATE_KV.put("atom_etag", pluginCheck.etag);
    }
    if (shareCheck.modified) {
      await env.STATE_KV.put("last_share_commit", shareCheck.latest.value);
      if (shareCheck.etag) await env.STATE_KV.put("share_atom_etag", shareCheck.etag);
    }
  }

  return { status: shouldDispatch ? "dispatched" : "up_to_date", ...results };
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
      const lastShare = env.STATE_KV ? await env.STATE_KV.get("last_share_commit") : null;
      return Response.json({
        ok: true,
        upstreams: ["nolan2628/ZVE10-Plugin", "nolan2628/ZVP-Share"],
        target: TARGET_REPO,
        last_dispatched_tag: lastTag,
        last_share_commit: lastShare,
      });
    }
    return new Response("Not Found", { status: 404 });
  },
};
