# Crash relay

The app saves a crash log when it crashes and sends it here on the next launch. This
Cloudflare Worker files it as a GitHub issue: the first report of a crash opens an issue
titled `Crash: … [crash:xxxxxxxx]`, and repeats of the same crash are added to it as
comments. The **Crash breakdown** issue (`.github/workflows/crash-breakdown.yml`) then
counts them by crash, version, Android version and device.

The Worker holds the GitHub token, so the token never ships inside the APK where anyone
could pull it out. Without a relay, the app still works: after a crash it offers a
filled-in GitHub issue that the user submits themselves.

## Set it up (about 10 minutes, free)

1. **GitHub token.** github.com > Settings > Developer settings > Fine-grained tokens >
   Generate new token. Repository access: only `TRMNL/NoctraReader`. Permissions:
   Issues, Read and write. Copy the token.
2. **Worker.** dash.cloudflare.com > Workers & Pages > Create > Create Worker, name it
   `noctra-crash-relay`, Deploy. Then Edit code, replace everything with `worker.js` from
   this folder, and Deploy again.
3. **Settings.** In the Worker: Settings > Variables and secrets. Add a **Secret**
   `GITHUB_TOKEN` (the token from step 1) and a **Text** variable `GITHUB_REPO` =
   `TRMNL/NoctraReader`.
4. **Tell the app.** Copy the Worker's URL (`https://noctra-crash-relay.<you>.workers.dev`).
   In the GitHub repository: Settings > Secrets and variables > Actions > Variables >
   New repository variable `CRASH_REPORT_URL` with that URL. Builds made after this send
   crash reports automatically.

With the Wrangler CLI instead of the dashboard: `npx wrangler deploy` in this folder, then
`npx wrangler secret put GITHUB_TOKEN`.

To check it works, open the Worker URL in a browser: it answers "Noctra crash relay".

## Limits

- At most 10 reports an hour from one address, 64 KB a report.
- An issue takes at most 100 repeat comments; later repeats still get the issue's link.
- Reports can't @mention anyone or link issues (those characters are stripped).
- If the token is ever leaked or abused, delete it on GitHub and make a new one; the app
  needs no update.
