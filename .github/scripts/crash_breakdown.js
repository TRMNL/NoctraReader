// Builds the "Crash breakdown" issue from every crash issue (title ends in [crash:xxxxxxxx]).
// Each crash issue counts its opening report plus every comment the crash relay added.
// Run by .github/workflows/crash-breakdown.yml through actions/github-script.

const MARKER = /\[crash:([0-9a-f]{8})\]/;
const META = /<!-- noctra-crash (\{.*?\}) -->/;
const DAY = 86_400_000;

function meta(body) {
  const m = (body || "").match(META);
  if (!m) return null;
  try {
    return JSON.parse(m[1]);
  } catch {
    return null;
  }
}

async function ensureLabel(github, repo, name, color, description) {
  try {
    await github.rest.issues.createLabel({ ...repo, name, color, description });
  } catch (e) {
    if (e.status !== 422) throw e; // 422: it exists
  }
}

/** Labels a crash issue someone opened by hand, and closes it if that crash already has an open issue. */
async function triage(github, repo, issue, all) {
  const sig = issue.title.match(MARKER)?.[1];
  if (!sig) return;
  if (!issue.labels.some((l) => (l.name || l) === "crash")) {
    await github.rest.issues.addLabels({ ...repo, issue_number: issue.number, labels: ["crash"] });
  }
  const older = all.find((i) => i.sig === sig && i.state === "open" && i.number < issue.number);
  if (older && issue.state === "open") {
    await github.rest.issues.createComment({
      ...repo, issue_number: issue.number,
      body: `Same crash as #${older.number}, so it's counted there. Thanks for reporting it!`,
    });
    await github.rest.issues.update({ ...repo, issue_number: issue.number, state: "closed", state_reason: "duplicate" });
    issue.state = "closed";
  }
}

async function collect(github, repo) {
  const issues = await github.paginate(github.rest.issues.listForRepo, { ...repo, labels: "crash", state: "all", per_page: 100 });
  const out = [];
  for (const issue of issues) {
    if (issue.pull_request) continue;
    const sig = issue.title.match(MARKER)?.[1];
    if (!sig) continue;
    const reports = [];
    const first = meta(issue.body);
    reports.push(first || { sig, time: Date.parse(issue.created_at) });
    if (issue.comments > 0) {
      const comments = await github.paginate(github.rest.issues.listComments, { ...repo, issue_number: issue.number, per_page: 100 });
      for (const c of comments) {
        const m = meta(c.body);
        if (m) reports.push(m);
      }
    }
    out.push({ number: issue.number, url: issue.html_url, title: issue.title, state: issue.state, sig, reports });
  }
  return out;
}

const esc = (s) => String(s ?? "").replace(/\|/g, "\\|").replace(/[@#]/g, "");
const date = (t) => new Date(t).toISOString().slice(0, 10);

function tally(reports, key) {
  const counts = new Map();
  for (const r of reports) {
    const k = key(r) || "unknown";
    counts.set(k, (counts.get(k) || 0) + 1);
  }
  return [...counts.entries()].sort((a, b) => b[1] - a[1]);
}

function render(issues, now) {
  const all = issues.flatMap((i) => i.reports.map((r) => ({ ...r, issue: i })));
  const recent = (days) => all.filter((r) => now - (r.time || 0) < days * DAY);
  const bySig = new Map();
  for (const i of issues) {
    const g = bySig.get(i.sig) || { sig: i.sig, issues: [], reports: [] };
    g.issues.push(i);
    g.reports.push(...i.reports);
    bySig.set(i.sig, g);
  }
  const groups = [...bySig.values()].map((g) => {
    g.issues.sort((a, b) => b.number - a.number);
    g.main = g.issues.find((i) => i.state === "open") || g.issues[0];
    g.week = g.reports.filter((r) => now - (r.time || 0) < 7 * DAY).length;
    g.last = Math.max(...g.reports.map((r) => r.time || 0));
    return g;
  }).sort((a, b) => b.week - a.week || b.reports.length - a.reports.length);

  const open = groups.filter((g) => g.main.state === "open");
  const lines = [
    "Updated automatically from the issues labelled `crash`. Don't edit: changes are overwritten.",
    "",
    `**${all.length}** crash reports in total, **${recent(7).length}** in the last 7 days and **${recent(30).length}** in the last 30.`,
    `**${groups.length}** different crashes, **${open.length}** still open.`,
    "",
    "### Crashes",
    "",
    "| Crash | Reports | Last 7 days | Versions | Devices | Last seen | Status |",
    "|---|---:|---:|---|---:|---|---|",
  ];
  for (const g of groups) {
    const versions = tally(g.reports, (r) => r.version).map(([v]) => v).slice(0, 4).join(", ");
    const devices = new Set(g.reports.map((r) => r.device)).size;
    const title = esc(g.main.title.replace(MARKER, "").replace(/^Crash:\s*/, "").trim()).slice(0, 90);
    const status = g.main.state === "open" ? "open" : "fixed";
    lines.push(`| [${title}](${g.main.url}) | ${g.reports.length} | ${g.week} | ${esc(versions)} | ${devices} | ${date(g.last)} | ${status} |`);
  }
  const table = (heading, rows) => {
    lines.push("", `### ${heading}`, "", "| | Reports |", "|---|---:|");
    for (const [k, n] of rows) lines.push(`| ${esc(k)} | ${n} |`);
  };
  table("By app version", tally(all, (r) => r.version).slice(0, 15));
  table("By Android version", tally(all, (r) => r.android?.replace(/\s*\(.*\)/, "")).slice(0, 10));
  table("Top devices", tally(all, (r) => r.device).slice(0, 10));
  lines.push("", `_Last updated ${new Date(now).toISOString().replace("T", " ").slice(0, 16)} UTC._`);
  return lines.join("\n");
}

module.exports = async ({ github, context }) => {
  const repo = context.repo;
  await ensureLabel(github, repo, "crash", "b60205", "Crash report from the app");
  await ensureLabel(github, repo, "crash-breakdown", "5319e7", "The crash breakdown issue");

  let issues = await collect(github, repo);
  const event = context.payload.issue;
  if (context.eventName === "issues" && event && context.payload.action === "opened") {
    const listed = issues.find((i) => i.number === event.number);
    await triage(github, repo, event, issues);
    if (!listed && MARKER.test(event.title)) issues = await collect(github, repo); // just labelled
    else if (listed) listed.state = event.state;
  }

  const body = render(issues, Date.now());
  const [existing] = await github.paginate(github.rest.issues.listForRepo, { ...repo, labels: "crash-breakdown", state: "all", per_page: 100 });
  if (existing) {
    if (existing.body !== body) await github.rest.issues.update({ ...repo, issue_number: existing.number, body, state: "open" });
  } else {
    await github.rest.issues.create({ ...repo, title: "Crash breakdown", body, labels: ["crash-breakdown"] });
  }
};

module.exports.render = render;
module.exports.meta = meta;
