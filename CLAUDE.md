# Working on Noctra

- Every change that users would notice gets a line in `CHANGELOG.md`, written for
  readers of the app (what's new, improved or fixed for them), under `### New`,
  `### Improved` or `### Fixed`. Put it under `## Unreleased` at the top until the
  version is chosen.
- Shipping version X.Y.Z: rename `## Unreleased` to `## X.Y.Z — YYYY-MM-DD`, set
  `noctra.version=X.Y.Z` in `android/gradle.properties`, then push tag `vX.Y.Z`. The app
  shows that section as "What's new" after updating; CI and the release workflow fail
  without it. Check with `python3 .github/scripts/release_notes.py X.Y.Z`.
