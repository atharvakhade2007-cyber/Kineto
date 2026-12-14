# Repo report: FileShare

main @ 91e3e749 · indexed 2026-12-14 · 56 files · health 7.5/10 (Good)

Written from the index by a template: no model, $0.

Health is 7.5 out of 10, Good. Start with `NearbyHome`, the first refactor to do.

## Do these first

1. Code health: Break up NearbyHome (CCN 70, 904 lines). Complex method; 2 files import it; 5 changes in 90 days. (`app/src/main/java/com/example/fileshare/ui/NearbyHome.kt:157`)

## 1. Security

No live secrets in tracked files.

## 2. Code health: refactor first

Start with the Fix-first items, then the lowest-scoring files.

- Break up NearbyHome (CCN 70, 904 lines). Complex method; 2 files import it; 5 changes in 90 days.
  `app/src/main/java/com/example/fileshare/ui/NearbyHome.kt:157` (NearbyHome)
  inferred · medium confidence
- Break up SettingsScreen (CCN 40, 541 lines). Complex method; 1 file imports it; 1 change in 90 days.
  `app/src/main/java/com/example/fileshare/ui/SettingsScreen.kt:71` (SettingsScreen)
  inferred · medium confidence
- Break up configureRoutes (CCN 46, 375 lines). Complex method; 3 files import it; 3 changes in 90 days.
  `app/src/main/java/com/example/fileshare/service/FileShareServerService.kt:372` (configureRoutes)
  inferred · medium confidence
- Break up QueuedItemsScreen (CCN 20, 268 lines). Complex method; 2 files import it; 2 changes in 90 days.
  `app/src/main/java/com/example/fileshare/ui/QueuedItemsScreen.kt:100` (QueuedItemsScreen)
  inferred · medium confidence
- Health 4.1/10 over 1,445 lines, one of the lowest-scoring production files. Open its health page for the findings behind the score.
  `app/src/main/java/com/example/fileshare/ui/NearbyHome.kt`
  inferred · medium confidence
- Health 4.3/10 over 1,600 lines, one of the lowest-scoring production files. Open its health page for the findings behind the score.
  `app/src/main/java/com/example/fileshare/nearby/NearbyTransferManager.kt`
  inferred · medium confidence
- Health 6.2/10 over 659 lines, one of the lowest-scoring production files. Open its health page for the findings behind the score.
  `app/src/main/java/com/example/fileshare/ui/SettingsScreen.kt`
  inferred · medium confidence

## 3. Ownership

5 of 5 components rest on one person: a standing risk to plan around, not a task to finish. Owners are counted, never named.

- 5 of 5 components rest on one person. Pair a second reviewer on them.
  measured · medium confidence

## Turn on more

- Keep the index in sync on commit: `repowise hook install`
- Answers that explain how and why: `repowise config set provider <provider>`
- Add a test coverage report: `repowise coverage setup`
- Connect GitHub or GitLab issues: `repowise config set-secret REPOWISE_PLUGIN_FORGE_TOKEN`

---

Report at 91e3e749. Since then: `repowise report repo --since-last`
