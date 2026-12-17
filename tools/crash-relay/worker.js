// Noctra crash relay: a Cloudflare Worker that turns crash logs sent by the app into
// GitHub issues. It holds the GitHub token, so the token never ships inside the APK.
//
// The same crash (same signature) goes to one issue: the first report opens it and later
// ones are added as comments, which the "Crash breakdown" workflow counts. A crash that
// comes back after its issue was closed opens a new issue that links the old one.
//
// Settings (Workers > your worker > Settings > Variables and secrets):
//   GITHUB_TOKEN  secret: fine-grained token with Issues read/write on the repository
//   GITHUB_REPO   text: owner/name, e.g. TRMNL/NoctraReader

const MAX_BODY = 64 * 1024;
const MAX_COMMENTS = 100; // after this many, an issue only counts the report, quietly
const PER_IP_PER_HOUR = 10;
const recent = new Map(); // ip -> timestamps; per isolate, a light brake on floods

export default {
  async fetch(request, env) {
    if (request.method !== "POST") return text("Noctra crash relay", 200);

    const ip = request.headers.get("CF-Connecting-IP") || "?";
    if (limited(ip)) return text("Too many reports", 429);

    const raw = await request.text();
    if (raw.length > MAX_BODY) return text("Too large", 413);
    let report;
    try {
      report = validate(JSON.parse(raw));
    } catch (e) {
      return text("Bad report: " + e.message, 400);
    }

    try {
      const url = await file(env, report);
      return Response.json({ url });
    } catch (e) {
      return text("GitHub error: " + e.message, 502);
    }
  },
};

function limited(ip) {
  const now = Date.now();
  const times = (recent.get(ip) || []).filter((t) => now - t < 3600_000);
  times.push(now);
  recent.set(ip, times);
  return times.length > PER_IP_PER_HOUR;
}

function validate(r) {
  const str = (v, max) => {
    if (typeof v !== "string") throw new Error("missing field");
    return v.slice(0, max);
  };
  const out = {
    signature: str(r.signature, 8),
    title: str(r.title, 200),
    stackTrace: str(r.stackTrace, 32000),
    thread: str(r.thread, 100),
    time: Number(r.time) || Date.now(),
    appVersion: str(r.appVersion, 40),
    device: str(r.device, 100),
    android: str(r.android, 40),
    screen: typeof r.screen === "string" ? r.screen.slice(0, 60) : "",
  };
  if (!/^[0-9a-f]{8}$/.test(out.signature)) throw new Error("signature");
  if (!/^\d+\.\d+\.\d+/.test(out.appVersion)) throw new Error("version");
  // No @mentions or #refs from report text: they would ping people or link issues.
  for (const k of ["title", "thread", "device", "android", "screen"]) out[k] = out[k].replace(/[@#]/g, "");
  return out;
}

async function file(env, r) {
  const repo = env.GITHUB_REPO;
  const marker = `[crash:${r.signature}]`;
  const found = await gh(env, "GET",
    `/search/issues?q=${encodeURIComponent(`repo:${repo} is:issue in:title "${marker}"`)}&sort=created&order=desc&per_page=5`);
  const issues = (found.items || []).filter((i) => i.title.includes(marker));
  const open = issues.find((i) => i.state === "open");

  if (open) {
    if (open.comments < MAX_COMMENTS) {
      await gh(env, "POST", `/repos/${repo}/issues/${open.number}/comments`, { body: body(r, "Happened again.") });
    }
    return open.html_url;
  }

  const closed = issues[0];
  const note = closed ? `This crash came back after #${closed.number} was closed.` : "";
  const created = await gh(env, "POST", `/repos/${repo}/issues`, {
    title: `Crash: ${r.title.slice(0, 120)} ${marker}`,
    body: body(r, note),
    labels: ["crash"],
  });
  return created.html_url;
}

// Same layout as CrashReporter.issueBody in the app, so the breakdown reads both.
function body(r, note) {
  const meta = { sig: r.signature, version: r.appVersion, device: r.device, android: r.android, time: r.time };
  const fence = "```";
  const lines = [`<!-- noctra-crash ${JSON.stringify(meta)} -->`];
  if (note) lines.push(note, "");
  lines.push(`**Version:** ${r.appVersion}  `, `**Device:** ${r.device}, Android ${r.android}  `);
  if (r.screen) lines.push(`**Screen:** ${r.screen}  `);
  lines.push(`**Thread:** ${r.thread}`, "", fence, r.stackTrace.replace(/```/g, "'''"), fence);
  return lines.join("\n");
}

async function gh(env, method, path, payload) {
  const res = await fetch("https://api.github.com" + path, {
    method,
    headers: {
      Authorization: `Bearer ${env.GITHUB_TOKEN}`,
      Accept: "application/vnd.github+json",
      "User-Agent": "noctra-crash-relay",
      "X-GitHub-Api-Version": "2022-11-28",
    },
    body: payload ? JSON.stringify(payload) : undefined,
  });
  if (!res.ok) throw new Error(`${res.status} on ${method} ${path.split("?")[0]}`);
  return res.json();
}

function text(s, status) {
  return new Response(s, { status, headers: { "Content-Type": "text/plain" } });
}
