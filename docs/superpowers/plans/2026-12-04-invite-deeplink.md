# Invite Deep Link Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `keygo://invite?s=…&c=…` opens Connect server with the invite applied, as a synthetic back stack `[Settings, Account, ConnectServer(invite)]` on the Settings tab, under the unlock gate.

**Architecture:** `feature:account` contributes a `LinkMatcher` whose `LinkMatch` carries the feature's own path. `app` maps each `PendingLink` kind to a placement (overlay or a tab whose root it prepends) and places links at launch and while running. A newer link wipes a link still waiting under the gate. `ConnectServerViewModel` applies a route's invite once, refusing it while already connected.

**Tech Stack:** Kotlin, Compose, Navigation 3 (1.2.0, `androidx.navigation3.runtime.deeplink`), Koin annotations, UniFFI Rust bindings, kotlin-test + Robolectric.

**Spec:** `docs/superpowers/specs/2026-12-04-invite-deeplink-design.md`

## Global Constraints

- Gate rules stay intact: `isGated`, `isCovered`, `visible()`, `whenUnlocked`, `lock()`; nothing under the gate is displayed or reachable by back before unlock.
- `feature:account` must not depend on `feature:settings`; only `app` knows Account sits under the Settings tab.
- Matchers are synchronous and network-free (Rust parse only).
- An invite never changes an existing server connection; a link never skips Trust this server; a link never opens the camera.
- The invite code never reaches logs: `ConnectServerRoute.toString()` must not print it; no `Log` of the uri.
- CLAUDE.md style: `Result` for expected failures, fakes over mocks, brace-less single-expression `if`/`else`, trailing commas.
- Build/test from WSL through Windows Gradle: `cmd.exe /c "gradlew.bat <tasks>"`. The UniFFI Kotlin bindings must be current: if `InviteLinkParser` is unresolved, run `cd rust && cargo build --release -p keygo-uniffi && cargo run -q -p uniffi-bindgen -- generate --library target/release/libkeygo_bindings.so --language kotlin --no-format --out-dir ../core/rust/build/generated/source/uniffi/kotlin/`.
- Known pre-existing failures to ignore: 8 in `:feature:auth:testDebugUnitTest` (biometric/migration) and 1 in `:feature:onboarding:testDebugUnitTest` (`enabling biometrics creates an account…`). Any *other* failure is real.

## Review Focus

1. A link arriving while the gate is up and an earlier link is waiting in a *tab*: the tab must be back at its root (Task 4 pins it).
2. An invite arriving under a live session while an overlay link flow (TOTP import) is showing: the overlay is cleared, the Settings tab shows the flow (Task 3 pins it).
3. Back from the restored invite flow after unlock walks ConnectServer → Account → Settings and never re-shows the gate (Task 3 pins it).
4. An invite opened while already connected never calls `checkServer`/verify, so no network request is made for a link that will be refused (Task 1 pins it).
5. A malformed `keygo://invite` (and a `keygo://` link that is not an invite) — the first is rejected before the gate, the second does not match at all (Task 2 pins it).

---

### Task 1: Connect server applies a route's invite

**Files:**
- Modify: `feature/account/src/main/kotlin/de/davis/keygo/feature/account/presentation/AccountEntries.kt` (`ConnectServerRoute`)
- Modify: `feature/account/src/main/kotlin/de/davis/keygo/feature/account/presentation/setup/ConnectServerViewModel.kt`
- Modify: `feature/account/src/main/kotlin/de/davis/keygo/feature/account/presentation/setup/model/ConnectServerUiState.kt`, `ConnectServerUiEvent.kt`, `ConnectServerEvent.kt`
- Modify: `feature/account/src/main/kotlin/de/davis/keygo/feature/account/presentation/setup/ConnectServerScreen.kt`
- Create: `feature/account/src/main/kotlin/de/davis/keygo/feature/account/presentation/setup/components/AlreadyConnectedDialog.kt`
- Create: `feature/account/src/main/kotlin/de/davis/keygo/feature/account/presentation/InvalidInviteDialog.kt` (public)
- Modify: `feature/account/src/main/res/values/strings.xml`, `values-de/strings.xml`
- Test: `feature/account/src/test/kotlin/de/davis/keygo/feature/account/presentation/setup/ConnectServerViewModelTest.kt`, plus `ConnectServerRouteTest.kt` (same package as the route's test dir)

**Interfaces:**
- Produces: `data class ConnectServerRoute(val scanInvite: Boolean = false, val invite: String? = null) : NavKey` with an overridden `toString()` that prints `invite` as `<redacted>` when non-null.
- Produces: `@Composable fun InvalidInviteDialog(onDismiss: () -> Unit, modifier: Modifier = Modifier)` (public, `de.davis.keygo.feature.account.presentation`), showing the same wording as `InviteScanErrorDialog` for `InviteError.Invalid(InviteLinkError.NotAnInvite)`.
- Produces: `ConnectServerViewModel` gains constructor param `private val serverLinkRepository: ServerLinkRepository` (after `syncRepository`).
- Produces: `ConnectServerUiState.alreadyConnectedTo: String? = null` (the `ServerLink.Connected.authority`), `ConnectServerUiEvent.DismissAlreadyConnected`, `ConnectServerEvent.LeaveAlreadyConnected` (screen maps it to `navigateUp()`).

- [ ] **Step 1: Write the failing tests** in `ConnectServerViewModelTest` (add `serverLinks = FakeServerLinkRepository()` and pass it to the factory):

```kotlin
@Test
fun an_invite_on_the_route_asks_to_trust_its_server_without_the_camera() = runTest(dispatcher) {
    val vm = viewModel(ConnectServerRoute(invite = INVITE_LINK))
    runCurrent()

    val state = vm.state.value
    assertFalse(state.scanInvite)
    assertEquals(ConnectServerStep.TrustServer, state.step)
    assertEquals("7KQ2M9XD4HPA", state.chooseUsernameState.inviteTextFieldState.text.toString())
    assertEquals(null, state.alreadyConnectedTo)
}

@Test
fun an_invite_while_connected_is_refused_without_contacting_any_server() = runTest(dispatcher) {
    serverLinks.link.value = ServerLink.Connected(UUID.randomUUID(), "https://home.example.net", "me")
    val vm = viewModel(ConnectServerRoute(invite = INVITE_LINK))
    runCurrent()

    assertEquals("home.example.net", vm.state.value.alreadyConnectedTo)
    assertEquals(ConnectServerStep.EnterDomain, vm.state.value.step)
    assertTrue(repository.checked.isEmpty())
}

@Test
fun dismissing_already_connected_leaves_the_flow() = runTest(dispatcher) {
    serverLinks.link.value = ServerLink.Connected(UUID.randomUUID(), "https://home.example.net", "me")
    val vm = viewModel(ConnectServerRoute(invite = INVITE_LINK))
    runCurrent()

    vm.onEvent(ConnectServerUiEvent.DismissAlreadyConnected)

    assertEquals(ConnectServerEvent.LeaveAlreadyConnected, vm.event.first())
}

@Test
fun an_invite_on_the_route_to_an_unreachable_server_reports_it() = runTest(dispatcher) {
    repository.result = Result.Failure(SyncError.Network(NetworkFailure.Timeout))
    val vm = viewModel(ConnectServerRoute(invite = INVITE_LINK))
    runCurrent()

    assertIs<InviteError.Unreachable>(vm.state.value.inviteScanError)
    assertFalse(vm.state.value.scanInvite)
}
```

And `ConnectServerRouteTest`:

```kotlin
@Test
fun the_invite_never_appears_in_the_route_description() {
    assertFalse("7KQ2" in ConnectServerRoute(invite = "keygo://invite?s=x&c=7KQ2-M9XD-4HPA").toString())
}
```

- [ ] **Step 2: Run, expect compile failures / FAIL**

Run: `cmd.exe /c "gradlew.bat :feature:account:testDebugUnitTest"`
Expected: FAIL (unknown `invite` param, `alreadyConnectedTo`, …).

- [ ] **Step 3: Implement.** In the view model, apply `route.invite` once in `init`: `serverLinkRepository.observeLink().first()`; `Connected` → set `alreadyConnectedTo` and stop; `None` → run the existing verification (`verifyInvite(listOf(invite))` → `useInvite` / `InviteScan.Failed`). Factor the shared part out of `onCodesScanned` and put the connected check in it, so a scan is covered too. Track the link's verification so `scanInvite` (camera) stays false for it: `scanInvite` must be true only for `Scanning`, and for `Verifying` only when the verification came from the scanner. `DismissAlreadyConnected` sends `LeaveAlreadyConnected`. Screen: show `AlreadyConnectedDialog(server = alreadyConnectedTo, onDismiss = …)`; `LeaveAlreadyConnected` → `navigateUp()`. Strings (en/de): `invite_already_connected_title` "Already connected", `invite_already_connected_text` "You're already connected to %1$s. Sign out of it first to use this invite.", reuse `invite_scan_error_dismiss` for the button.

- [ ] **Step 4: Run, expect PASS** (same command; all existing scan tests still pass).

- [ ] **Step 5: Commit**

```bash
git add feature/account
git commit -m "feat(account): apply an invite handed in by the route"
```

---

### Task 2: The invite link contract and matcher

**Files:**
- Modify: `core/ui/src/main/kotlin/de/davis/keygo/core/ui/navigation/PendingLink.kt`, `LinkMatcher.kt`
- Create: `feature/account/src/main/kotlin/de/davis/keygo/feature/account/presentation/ServerInviteLinkMatcher.kt`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `feature/auth/.../AuthContent.kt` (`PendingLink.subtitle()`), `feature/auth/src/main/res/values{,-de}/strings.xml`
- Modify: `feature/onboarding/.../WelcomeContent.kt` (`welcomeText`), `feature/onboarding/src/main/res/values{,-de}/strings.xml`
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/RejectedLinkDialog.kt`
- Test: `feature/account/src/test/kotlin/de/davis/keygo/feature/account/presentation/ServerInviteLinkMatcherTest.kt`

**Interfaces:**
- Consumes: `ConnectServerRoute(invite = …)`, `InvalidInviteDialog` (Task 1).
- Produces: `PendingLink.ServerInvite`; `LinkMatch(key, kind, isReadable, backStack: List<NavKey> = listOf(key))`.
- Produces: `@Single(binds = [LinkMatcher::class]) class ServerInviteLinkMatcher(private val inviteLinkParser: InviteLinkParser) : LinkMatcher()`, returning `backStack = listOf(AccountRoute, key)`.

- [ ] **Step 1: Write the failing test** (`@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])`, `FakeInviteLinkParser` with `INVITE_LINK` mapped as in `ConnectServerViewModelTest`):

```kotlin
@Test fun a_readable_invite_leads_through_account_to_connect_server() {
    val match = assertNotNull(match(INVITE_LINK))
    assertTrue(match.isReadable)
    assertEquals(PendingLink.ServerInvite, match.kind)
    assertEquals(ConnectServerRoute(invite = INVITE_LINK), match.key)
    assertEquals(listOf(AccountRoute, ConnectServerRoute(invite = INVITE_LINK)), match.backStack)
}
@Test fun a_malformed_invite_still_matches_but_is_unreadable() {
    assertFalse(assertNotNull(match("keygo://invite?s=nope")).isReadable)
}
@Test fun the_host_and_scheme_are_matched_without_regard_to_case() {
    assertNotNull(match("KEYGO://INVITE?s=x"))
}
@Test fun other_links_do_not_match() {
    assertNull(match("keygo://item/1"))
    assertNull(match("otpauth://totp/x?secret=A"))
    assertNull(match("https://invite.example.org/?c=1"))
}
```

`match(uri) = matcher.match(DeepLinkRequest(uri.toUri()))`; the uri handed to the route is the request's uri string as received.

- [ ] **Step 2: Run, expect FAIL** — `cmd.exe /c "gradlew.bat :feature:account:testDebugUnitTest --tests *ServerInviteLinkMatcherTest"`.

- [ ] **Step 3: Implement** the enum entry, `LinkMatch.backStack`, and the matcher (scheme `keygo`, host `invite`, `isReadable = inviteLinkParser.parseWithResult(uri).isSuccess()`). Manifest: a second `VIEW` / `DEFAULT` / `BROWSABLE` intent filter on `MainActivity` with `<data android:scheme="keygo" android:host="invite" />`. Wording (en/de): `pending_server_invite_subtitle` "Unlock your vault to connect to this server."; `welcome_server_invite_title` "One more step to connect"; `welcome_server_invite_subtitle` "Complete your account setup to connect to this server." `RejectedLinkDialog`: `ServerInvite -> InvalidInviteDialog(onDismiss)`.

- [ ] **Step 4: Run, expect PASS** — `cmd.exe /c "gradlew.bat :feature:account:testDebugUnitTest :feature:totp:testPlayStoreDebugUnitTest :app:testPlayStoreDebugUnitTest"`.

- [ ] **Step 5: Commit** — `git commit -m "feat(account): match keygo://invite links"`.

---

### Task 3: Tab placement for links

**Files:**
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/DeepLinks.kt`
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigationState.kt`
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigator.kt` (`openDeepLink`)
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/AppViewModel.kt` (`DeepLink(match.backStack, match.kind)`), `MainActivity.kt`
- Test: `app/src/test/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigatorTest.kt`

**Interfaces:**
- Consumes: `LinkMatch.backStack`, `PendingLink.ServerInvite` (Task 2).
- Produces:
  - `data class DeepLink(val backStack: List<NavKey>, val pending: PendingLink)` (replaces `destination`).
  - `sealed interface LinkPlacement { data object Overlay : LinkPlacement; data class Tab(val root: NavKey) : LinkPlacement }` and `fun PendingLink.placement(): LinkPlacement` (exhaustive: `TotpImport -> Overlay`, `ServerInvite -> Tab(SettingsRoute)`).
  - `data class NavigationLaunch(val overlay: List<NavKey>, val tab: TabLaunch? = null)`, `data class TabLaunch(val root: NavKey, val stack: List<NavKey>)` and `fun launchNavigation(link: DeepLink?, hasAccess: Boolean, isSessionActive: Boolean): NavigationLaunch` (replaces `launchStack`).
  - `rememberAppNavigationState(launch: NavigationLaunch, startRoute: NavKey, topLevelRoutes: Set<NavKey>)`: selected tab starts on `launch.tab?.root ?: startRoute`; that tab's stack starts as `launch.tab.stack`.
  - `AppNavigationState(overlayStack, topLevelRoute, backStacks, waitingLinkTab: MutableState<NavKey?>)` — the field is used in Task 4; here it is only threaded through (saved like `topLevelRoute`, nullable).

- [ ] **Step 1: Write the failing tests.** Add `INVITE_LINK = DeepLink(listOf(AccountRoute, ConnectServerRoute(invite = "keygo://invite?s=x&c=y")), PendingLink.ServerInvite)` and a test helper that builds a navigator from a `NavigationLaunch`. Update existing tests from `launchStack` / `destination` to the new names (overlay results unchanged). New tests:

```kotlin
@Test fun an_invite_at_launch_waits_in_the_settings_tab_under_the_gate() {
    val launch = launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = false)
    assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), launch.overlay)
    assertEquals(TabLaunch(SettingsRoute, listOf(SettingsRoute) + INVITE_LINK.backStack), launch.tab)
}
@Test fun an_invite_at_launch_without_an_account_waits_under_first_run() // overlay == [OnboardingRoute(ServerInvite)], same tab
@Test fun an_invite_at_launch_under_a_live_session_opens_in_its_tab() // overlay empty, same tab
@Test fun the_gate_hides_the_invite_tab_until_unlock() {
    val nav = launched(launchNavigation(INVITE_LINK, true, false))
    assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), nav.displayed)
    nav.unlock()
    assertEquals(SettingsRoute, nav.state.topLevelRoute)
    assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, nav.displayed)
}
@Test fun back_from_the_invite_walks_up_to_settings() // after unlock: goBack twice → [SettingsRoute]; never AuthRoute
@Test fun an_invite_arriving_under_a_live_session_replaces_an_import_flow() {
    val nav = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))
    nav.openDeepLink(INVITE_LINK, isSessionActive = true)
    assertFalse(nav.state.isOverlaid)
    assertEquals(SettingsRoute, nav.state.topLevelRoute)
    assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, nav.shown)
}
@Test fun an_invite_arriving_after_the_session_ended_is_gated() // unlocked(); openDeepLink(INVITE, false) → overlay == [AuthRoute(ServerInvite)], tab replaced
@Test fun an_invite_arriving_under_the_gate_slides_into_its_tab() // navigator() (gate up); openDeepLink → overlay still [AuthRoute()], tab replaced+selected
```

- [ ] **Step 2: Run, expect FAIL** — `cmd.exe /c "gradlew.bat :app:testPlayStoreDebugUnitTest --tests *AppNavigatorTest"`.

- [ ] **Step 3: Implement.** `launchNavigation`: overlay links behave exactly as `launchStack` did, with `backStack` in place of the single destination; tab links put `[root] + backStack` in `tab` and leave only the gate / first run (or nothing under a live session) on the overlay. `openDeepLink` for a `Tab` placement: if `isCovered`, drop every overlay entry below the top one, else clear the overlay and push `AuthRoute(pending)` when `!isSessionActive`; in both cases replace the tab's stack with `[root] + backStack` and select the tab. Overlay placement: unchanged apart from `backStack` (`addAll` instead of `add`). `MainActivity` remembers `launchNavigation(...)` the way it remembers `launchStack(...)` today.

- [ ] **Step 4: Run, expect PASS** — `cmd.exe /c "gradlew.bat :app:testPlayStoreDebugUnitTest"`.

- [ ] **Step 5: Commit** — `git commit -m "feat(app): place a link in its tab with a synthetic back stack"`.

---

### Task 4: A newer link wipes a link still waiting in a tab

**Files:**
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigationState.kt`, `AppNavigator.kt`
- Test: `app/src/test/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigatorTest.kt`

**Interfaces:**
- Consumes: `AppNavigationState.waitingLinkTab`, `NavigationLaunch.tab`, `LinkPlacement` (Task 3).
- Produces: `var AppNavigationState.waitingLinkTab: NavKey?` — set when a tab link is placed under the gate or first run (launch: `rememberAppNavigationState` seeds it from `launch.tab?.root` when `launch.overlay` is non-empty); cleared by `unlock()` and `finishFirstRun()`.

- [ ] **Step 1: Write the failing tests:**

```kotlin
@Test fun an_import_arriving_under_the_gate_wipes_a_waiting_invite() {
    val nav = launched(launchNavigation(INVITE_LINK, true, false))
    nav.openDeepLink(TOTP_LINK, isSessionActive = false)
    assertEquals(listOf(SettingsRoute), nav.state.backStacks.getValue(SettingsRoute).toList())
    assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute(pending = PendingLink.ServerInvite)), nav.shown)
    nav.unlock(); nav.clearOverlay()
    assertEquals(listOf(SettingsRoute), nav.shown) // no queued invite flow
}
@Test fun an_invite_arriving_under_the_gate_replaces_a_waiting_import() {
    val nav = launched(launchNavigation(TOTP_LINK, true, false))
    nav.openDeepLink(INVITE_LINK, isSessionActive = false)
    assertEquals(listOf(AuthRoute(pending = PendingLink.TotpImport)), nav.state.overlayStack.toList())
    assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, nav.state.backStacks.getValue(SettingsRoute).toList())
}
@Test fun a_link_after_unlock_leaves_an_earlier_invite_flow_alone() {
    val nav = launched(launchNavigation(INVITE_LINK, true, false))
    nav.unlock()
    nav.openDeepLink(TOTP_LINK, isSessionActive = true)
    assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, nav.state.backStacks.getValue(SettingsRoute).toList())
}
@Test fun finishing_first_run_ends_the_wait() // launch invite without account; finishFirstRun(); openDeepLink(TOTP, true) keeps the Settings stack
```

- [ ] **Step 2: Run, expect FAIL** — `cmd.exe /c "gradlew.bat :app:testPlayStoreDebugUnitTest --tests *AppNavigatorTest"`.

- [ ] **Step 3: Implement** in `openDeepLink`: when `isCovered` and `waitingLinkTab != null`, pop that tab to its base and clear the field before placing the new link; a tab link placed while covered (or while locked, under a fresh gate) sets the field to its root. `unlock()` and `finishFirstRun()` clear it.

- [ ] **Step 4: Run, expect PASS** — `cmd.exe /c "gradlew.bat :app:testPlayStoreDebugUnitTest"`.

- [ ] **Step 5: Commit** — `git commit -m "fix(app): a newer link wipes a link waiting in a tab"`.

---

### Task 5: Whole-branch verification

- [ ] **Step 1:** `cmd.exe /c "gradlew.bat --continue :app:testPlayStoreDebugUnitTest :feature:account:testDebugUnitTest :feature:totp:testPlayStoreDebugUnitTest :feature:auth:testDebugUnitTest :feature:onboarding:testDebugUnitTest"` — only the known pre-existing failures (Global Constraints) may remain.
- [ ] **Step 2:** `cmd.exe /c "gradlew.bat :app:assemblePlayStoreDebug"` builds (catches manifest and Koin wiring); check the Koin log lists `ServerInviteLinkMatcher`.
- [ ] **Step 3:** Record for the PR's manual checks: `adb shell am start -a android.intent.action.VIEW -d "keygo://invite?s=…&c=…"` cold (locked), with the app running locked, unlocked, while connected, and with a malformed link.
