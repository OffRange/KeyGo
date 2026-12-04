# Invite deep link (`keygo://invite`) — design

Branch: `feat/app/invite-deeplink` (from `refactor/deeplink-gate` / PR #131, with `v2` incl. #130 merged).

## Intent

A server admin creates an invite with `keygo-server invite create`, which prints a QR code of
`keygo://invite?s=<server url>&c=<code>`. Today the invite can only be used by scanning it
*inside* KeyGo (Account → Connect server → scan). The user wants the phone's own camera (or any
app) to open the link straight into KeyGo's Connect server flow with the invite applied, behind
the unlock gate, so joining a server is "scan, unlock, confirm, pick a username".

## Goals

- `keygo://invite?...` opens Connect server with the invite applied, landing on the
  **Trust this server** step, exactly as an in-app scan does today.
- Navigation follows nav3-recipes' synthetic back stack: the link builds
  `[Settings, Account, ConnectServer(invite)]` on the **Settings tab**. Up/back walk Account →
  Settings. The flow's own `navigateUp()` on success lands on Account, showing the new connection.
- The unlock gate (or first run, for a user without an account) sits over it, as for any link,
  worded for the invite.
- A malformed link is reported before the gate (no unlock for nothing), like a malformed
  `otpauth://` link.
- **Already connected** (user's decision, option A): an invite never changes an existing
  connection. Opening one while connected shows a dialog "You're already connected to X", and
  dismissing it leaves the user on Account, unchanged.

## Non-goals

- Switching servers from a link (sign out + connect). Deliberately not offered.
- Https App Links: self-hosted servers have arbitrary domains, so they cannot be verified.
- Changing the TOTP link's behaviour (it stays an overlay flow).

## Anti-goals (a failure even if it works)

- A link that connects, registers or signs in without the user confirming the server on
  Trust this server.
- A link that disturbs an existing server connection.
- The camera opening because of a link (the link already *is* the scan).
- The invite code appearing in logs.
- Anything under the gate becoming visible or reachable by back before unlock.

## Constraints

- Gate/navigation code is security-sensitive: the existing rules (`isGated`, `isCovered`,
  `visible()`, `whenUnlocked`, `lock()`) must keep holding; tab links must not open a path
  around them.
- `feature:account` must not depend on `feature:settings`; only `app` knows Account lives under
  the Settings tab (`EntryProvider` wires `onOpenAccount`).
- Matchers run synchronously on the main thread (`onCreate` / `onNewIntent`): parsing only, no
  network, no suspend.
- CLAUDE.md: `Result` for expected failures, fakes over mocks, brace-less single-expression
  branches, trailing commas.

## Approaches considered

1. **Feature gives its own path, app decides placement** — *chosen.* `LinkMatch` gains the
   feature's back stack (`[AccountRoute, ConnectServerRoute(invite)]`); `app` maps each
   `PendingLink` kind to a placement with one exhaustive `when` (overlay vs. a tab, whose root
   the app prepends). Matches existing ownership: the app already wires Settings → Account.
2. Feature names its tab itself — dropped: couples `feature:account` to `feature:settings` (or
   moves tab keys into core) to save one line in the app.
3. nav3 `withBackStack` / `BackStackMatcher` directly — dropped: its result has an internal
   constructor (can't carry kind / readability) and it still can't know the tab root, so it
   would be wrapped and need option 1's mapping anyway.

## Design

### `core:ui` — link contract

- `PendingLink` gains `ServerInvite`.
- `LinkMatch` gains `backStack: List<NavKey>`, defaulting to `listOf(key)`; it is the feature's
  own path, ending in `key`. TOTP keeps the default.

### `feature:account` — matcher

- `ServerInviteLinkMatcher : LinkMatcher`, `@Single(binds = [LinkMatcher::class])`. Matches
  scheme `keygo` + host `invite` (case-insensitive), otherwise null. `isReadable` =
  `InviteLinkParser.parseWithResult(uri)` succeeded (Rust parse only, no network).
  Returns `LinkMatch(key = ConnectServerRoute(invite = <uri as received>),
  kind = ServerInvite, isReadable, backStack = [AccountRoute, key])`.
- `ConnectServerRoute` gains `invite: String? = null` (next to `scanInvite`).
- Manifest: a second VIEW/BROWSABLE intent filter for `scheme="keygo" host="invite"`.

### `feature:account` — applying the invite

In `ConnectServerViewModel`, an `invite` on the route is applied once at start:

1. Read the current link (`ServerLinkRepository.observeLink().first()`).
   `Connected` → state `alreadyConnected = <authority>`; the screen shows the dialog; dismiss →
   `navigateUp()` (lands on Account). Nothing else happens.
2. Otherwise → the same verification the scan uses (`VerifyInviteLinksUseCase(listOf(invite))`
   → `useInvite` → Trust this server), but **without showing the camera**. Failures show the
   existing `InviteScanErrorDialog`; dismissing it leaves the user on Enter domain.

The connected check lives in the shared "apply invite" step, so a scan is covered too.

### `app` — placement and navigation

- `DeepLink` carries `backStack` (the feature path) instead of a single `destination`, plus
  `pending`. Placement comes from an exhaustive `when (pending)` in `DeepLinks.kt`:
  `TotpImport` → overlay; `ServerInvite` → tab `SettingsRoute`.
- **Launch** (`launchStack` → a launch description covering overlay *and* tabs):
  - overlay link: unchanged.
  - tab link: the tab's stack starts as `[tabRoot] + backStack`, `topLevelRoute` starts on that
    tab, and the overlay is just the gate / first run (or empty under a live session, the same
    rule as today: a live session opens links directly).
  `rememberAppNavigationState` takes the initial tab stacks and selected tab as well; they apply
  only on first creation, as `launchStack` does today.
- **While running** (`AppNavigator.openDeepLink`), for a tab link:
  - gate or first run up (`isCovered`): drop any earlier link flow under it (as today), replace
    the tab's stack with `[tabRoot] + backStack`, select the tab; the gate stays on top.
  - otherwise: clear the overlay (a newer link replaces an earlier link's flow), replace the
    tab's stack, select the tab, and push `AuthRoute(pending)` if the session is not active.
- **A newer link wipes a waiting tab link** (user's decision). The rule "the newest link
  replaces the one already waiting" must hold across placements. `AppNavigationState` keeps one
  saved field, the tab holding a link the user has not seen yet (`waitingLinkTab: NavKey?`,
  surviving process death like the stacks). It is set when a tab link is placed under the gate
  or first run (at launch or while running), and cleared by `unlock()` and `finishFirstRun()`.
  When any link arrives while `isCovered` and the field is set, that tab is reset to its root
  first (and the field cleared, then set again if the new link is itself a tab link). Under a
  live session nothing is waiting: the user has seen the earlier flow, so it is left as is.
- Gate wording: `pending_server_invite_subtitle` (auth) and `welcome_server_invite_*`
  (onboarding), English + German, next to the TOTP strings.
- `RejectedLinkDialog`: `ServerInvite` → a public invalid-invite dialog from `feature:account`
  (reusing `InviteScanErrorDialog`'s "invalid" wording).

## Testing

- `ServerInviteLinkMatcherTest` (feature:account): matches / doesn't match, readable vs. not
  (via `FakeInviteLinkParser`), back stack and kind.
- `AppNavigatorTest`: tab link at launch (gate, first run, live session), while running
  (covered, uncovered locked, uncovered live), replacing an overlay link flow, back after unlock
  walks the synthetic stack, nothing of the tab visible while gated.
- `ConnectServerViewModelTest`: invite + not connected → Trust this server with fields filled,
  camera not shown; invite + connected → already-connected state, no verification;
  unreachable server → error dialog.

Plus, for the waiting-link rule: an invite then an `otpauth://` link under the gate leaves the
Settings tab at its root and the picker under the gate; an `otpauth://` link then an invite
leaves the overlay as just the gate and the invite in Settings; after unlock, a new link
under a live session leaves an earlier tab flow alone.

## Calls made while writing this up (check these)

- The manifest intent filter goes in `app`'s manifest next to the `otpauth` one.
- After process death (or an identical link arriving twice), the restored route still carries
  the invite and the view model re-applies it, resetting the flow to Trust this server. The
  same happens today with `scanInvite = true`. Accepted for now.
- `RejectedLinkDialog` for `ServerInvite` shows one generic "this invite link is invalid"
  message: `LinkMatch` only says *whether* a link is readable, not why.
- `ConnectServerRoute`'s `toString()` must not print the invite (it holds the code), since nav
  keys can end up in logs.

## Left to the builder

- Exact type names (`LinkPlacement`, launch description shape).
- How the view model separates "verifying a link" from "scanner showing" (today
  `scanInvite` is true for both `Scanning` and `Verifying`).
- Copy for the already-connected dialog and gate strings (plain, matching existing tone).
