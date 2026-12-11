# Pending Link Slot Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the three places that encode "a deep link is waiting" (overlay entries under the cover, `waitingLinkTab`, the cover route's `pending` field) with one saved `pendingLink` slot, handled by one entry point and placed by one function.

**Architecture:** A link that cannot open now (cover up, or no session) is stored in `AppNavigationState.pendingLink` and nowhere else; newest wins by assignment. Lifting the cover (`unlock` / `finishFirstRun`) hands the slot to `place()`, the only code that knows placement (overlay for `tabRoot() == null`, otherwise that tab's root plus the link's back stack). Launch uses the same path: the start state is empty and `AppNavigator.launch()` runs once on first creation. The gate and first run read their wording from the slot instead of their route keys.

**Tech Stack:** Kotlin, Jetpack Navigation 3 (`NavBackStack`, `rememberNavBackStack`, `rememberSerializable`), kotlinx.serialization, Koin, kotlin-test.

**Spec:** No separate spec. The design was agreed in conversation on 2026-12-11 and is summarised in Goal/Architecture above. Background: `docs/superpowers/specs/2026-12-04-invite-deeplink-design.md`.

## Global Constraints

- Branch: `feat/app/invite-deeplink`. Do not push.
- The biometric prompt flow must not change. Only the source of the gate's wording moves; `AuthViewModel` and the prompt logic stay untouched apart from the route losing `pending`.
- Placement rules stay as they are: `PendingLink.tabRoot()` in `DeepLinks.kt` stays the only placement table (`TotpImport -> null`, `ServerInvite -> SettingsRoute`).
- A plain launch under a live session still opens on the gate. A launch link under a live session opens directly.
- Code style: brace-less single-expression `if`/`else`, trailing commas, sparse comments (only real traps), no em dashes in comments.
- Commits: one-line conventional subject, no body, no `Co-Authored-By`.
- Tests: kotlin-test, fakes over mocks, behavior/state assertions.
- Never run two Gradle builds at once. `OnboardingViewModelTest > enabling biometrics creates an account enrolled for them and moves on` already fails before this plan; any other failure is yours.
- After the last task run `graphify update .`.

## Intended behavior changes

These follow from "a waiting link is in no stack" and are expected test-expectation changes, not regressions:

1. While an invite waits under the gate or first run, the selected tab no longer switches to Settings. It switches when the cover lifts.
2. A newer link that replaces a waiting invite leaves the selected tab where it was (it used to leave Settings selected).
3. The cover route is never swapped when a newer link arrives; the same entry just reads new wording.

## Review Focus

1. **Process death or "Don't keep activities" while a link waits:** the slot must come back with the same link, and the launch link must not be applied a second time on recreation. Covered by the round-trip test in Task 1 plus the manual check in Task 3.
2. **A session that ends while a placed invite flow is open:** the next unlock must leave the Settings tab as it is, since the slot is empty. Test `a link under a later gate leaves an invite the user already saw` in Task 1.
3. **An already-seen TOTP flow on the overlay when a new link is placed under a live session:** it is replaced. Test `a link under a live session replaces a seen import flow` in Task 1.
4. **A gate restored from saved state with an empty slot:** unlock reveals what was there before, with no crash and no placement. Test `unlocking with nothing waiting changes nothing under the gate` in Task 1.
5. **Other activities that build `AuthRoute`** (Autofill, CreatePasskey, ProvidePasskey) must still compile and behave the same once `pending` is removed. Task 2's full build covers this.

---

### Task 1: The pending link slot in the app navigator

**Files:**
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigationState.kt`
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigator.kt`
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/DeepLinks.kt`
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/EntryProvider.kt:61-69`
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/MainActivity.kt`
- Modify: `feature/auth/src/main/kotlin/de/davis/keygo/feature/auth/presentation/AuthEntries.kt`, `AuthScreen.kt`
- Modify: `feature/onboarding/src/main/kotlin/de/davis/keygo/feature/onboarding/presentation/OnboardingEntries.kt`, `OnboardingScreen.kt`
- Test: `app/src/test/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigatorTest.kt`

**Interfaces:**
- Produces:
  - `AppNavigationState(overlayStack: NavBackStack<NavKey>, topLevelRoute: MutableState<NavKey>, backStacks: Map<NavKey, NavBackStack<NavKey>>, pendingLinkStack: NavBackStack<NavKey>, pendingLinkKind: MutableState<PendingLink?>)`
  - `var AppNavigationState.pendingLink: DeepLink?`: get is `pendingLinkKind?.let { DeepLink(pendingLinkStack.toList(), it) }`; set replaces both parts (`null` clears both).
  - `@Composable fun rememberAppNavigationState(startRoute: NavKey, topLevelRoutes: Set<NavKey>, onCreated: (AppNavigationState) -> Unit): AppNavigationState`
  - `fun AppNavigator.launch(link: DeepLink?, hasAccess: Boolean, isSessionActive: Boolean)`
  - `fun AppNavigator.openDeepLink(link: DeepLink, isSessionActive: Boolean)` (signature unchanged)
  - `fun EntryProviderScope<NavKey>.authEntries(metadata: Map<String, Any> = emptyMap(), pendingLink: () -> PendingLink?, onSuccess: () -> Unit)`
  - `fun AuthScreen(route: AuthRoute, pendingLink: PendingLink?, onSuccess: () -> Unit)`
  - `fun EntryProviderScope<NavKey>.onboardingEntries(metadata: Map<String, Any> = emptyMap(), pendingLink: () -> PendingLink?, onSuccess: () -> Unit)`
  - `fun OnboardingScreen(route: OnboardingRoute, pendingLink: PendingLink?, onSuccess: () -> Unit)`
- Removed: `waitingLinkTab`, `NavigationLaunch`, `TabLaunch`, `tabStack`, `launchNavigation`, `rewordCover`, `replaceOverlayLink`, `dropWaitingLink`, `openInTab`.

- [ ] **Step 1: Rewrite the test helpers and expectations in `AppNavigatorTest`**

Helpers:

```kotlin
private fun state(vararg overlay: NavKey) = AppNavigationState(
    overlayStack = NavBackStack(*overlay),
    topLevelRoute = mutableStateOf(RouteDestination.Home),
    backStacks = TOP_LEVEL_ROUTES.associateWith { NavBackStack<NavKey>(it) },
    pendingLinkStack = NavBackStack(),
    pendingLinkKind = mutableStateOf(null),
)

/** A navigator whose overlay starts as [overlay], bottom first; a cold start gate by default. */
private fun navigator(vararg overlay: NavKey): AppNavigator =
    AppNavigator(if (overlay.isEmpty()) state(AuthRoute()) else state(*overlay))

private fun launched(link: DeepLink?, hasAccess: Boolean, isSessionActive: Boolean = false) =
    AppNavigator(state()).apply { launch(link, hasAccess, isSessionActive) }
```

Keep `shown`, `displayed`, `settingsTab`, `unlocked()`, `INVITE_TAB`. Replace `linkLaunched(link, hasAccess)` by `launched(link, hasAccess)`.

Rewrite expectations mechanically:
- Every `AuthRoute(pending = X)` / `OnboardingRoute(pending = X)` in an expected overlay becomes `AuthRoute()` / `OnboardingRoute()`, plus `assertEquals(<link of kind X>, navigator.state.pendingLink)`.
- Every expectation of a link's back stack sitting under the cover (for example `[picker, AuthRoute(...)]`) becomes the cover alone plus the `pendingLink` assertion. The link shows only after `unlock()` / `finishFirstRun()`, and the existing post-reveal assertions stay as they are.
- Before reveal, `topLevelRoute` stays `RouteDestination.Home` and `settingsTab` stays `[SettingsRoute]` (behavior change 1).
- `an import arriving under the gate wipes a waiting invite`: after `unlock()` + `clearOverlay()` expect `shown == [RouteDestination.Home]` (behavior change 2).

Delete: `rewording the gate keeps its screen`, the three `an invite at launch ...` tests that assert `TabLaunch`, `a link that is not placed in a tab leaves the tabs at their roots`, `an invite under a live session waits for nothing`. Rename `a link arriving during first run rewords it` to `the newest link is the one that waits` and assert `pendingLink == TOTP_LINK`.

Add:

```kotlin
@Test fun `a launch link waits in the slot under the gate`() {
    val navigator = launched(INVITE_LINK, hasAccess = true)
    assertEquals(listOf(AuthRoute()), navigator.state.overlayStack.toList())
    assertEquals(INVITE_LINK, navigator.state.pendingLink)
}
@Test fun `a launch link under a live session is placed at once`() {
    val navigator = launched(INVITE_LINK, hasAccess = true, isSessionActive = true)
    assertEquals(null, navigator.state.pendingLink)
    assertEquals(SettingsRoute, navigator.state.topLevelRoute)
    assertEquals(INVITE_TAB, navigator.displayed)
}
@Test fun `unlock empties the slot`() {
    val navigator = launched(TOTP_LINK, hasAccess = true)
    navigator.unlock()
    assertEquals(null, navigator.state.pendingLink)
}
@Test fun `unlocking with nothing waiting changes nothing under the gate`() {
    val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute())
    navigator.unlock()
    assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
}
@Test fun `a link under a live session replaces a seen import flow`() {
    val navigator = navigator(OTHER_LINK_ROUTE)
    navigator.openDeepLink(TOTP_LINK, isSessionActive = true)
    assertEquals(TOTP_LINK.backStack, navigator.shown)
}
@Test fun `the slot round-trips a link`() {
    val state = state()
    state.pendingLink = INVITE_LINK
    assertEquals(INVITE_LINK, state.pendingLink)
    state.pendingLink = null
    assertEquals(null, state.pendingLink)
    assertTrue(state.pendingLinkStack.isEmpty())
}
```

Keep `a link under a later gate leaves an invite the user already saw`, `an invite arriving under a live session replaces what the tab held`, and `a plain launch under a live session still opens on the gate` (now `launched(null, hasAccess = true, isSessionActive = true)` → overlay `[AuthRoute()]`).

- [ ] **Step 2: Run the tests to verify they fail to compile**

Run: `./gradlew :app:testPlayStoreDebugUnitTest --tests '*AppNavigatorTest*'`
Expected: compilation errors on `pendingLinkStack`, `pendingLink` and `launch`.

- [ ] **Step 3: Add the slot to `AppNavigationState` and rewrite `rememberAppNavigationState`**

Persist the slot as two saveable parts, so it needs no custom `DeepLink` serializer: `rememberNavBackStack()` (empty) for the back stack and `rememberSerializable(startRoute, topLevelRoutes, serializer = MutableStateSerializer(PendingLink.serializer().nullable)) { mutableStateOf(null) }` for the kind. Every stack starts at its default: the overlay is empty, each tab is its own root, and `topLevelRoute` is `startRoute`. `onCreated` runs only when the state was created fresh, not when it was restored. Detect that inside the first `rememberSerializable` initializer:

```kotlin
var isNew = false
val topLevelRoute = rememberSerializable(...) { isNew = true; mutableStateOf(startRoute) }
// ... other remembered parts ...
return remember(startRoute, topLevelRoutes) {
    AppNavigationState(...).also { if (isNew) onCreated(it) }
}
```

Drop the `waitingLinkTab` part and its KDoc. Update the class KDoc: the overlay holds the gate, first run, or a placed self-contained flow; `pendingLink` holds a link that has not been shown yet.

- [ ] **Step 4: Rewrite the deep link half of `AppNavigator`**

```kotlin
fun launch(link: DeepLink?, hasAccess: Boolean, isSessionActive: Boolean) {
    if (link != null && isSessionActive) return place(link)
    state.pendingLink = link
    state.overlayStack.add(if (hasAccess) AuthRoute() else OnboardingRoute())
}

fun openDeepLink(link: DeepLink, isSessionActive: Boolean) {
    if (state.isCovered || !isSessionActive) {
        state.pendingLink = link
        lock()
    } else place(link)
}

private fun place(link: DeepLink) {
    state.overlayStack.clear()
    val root = link.pending.tabRoot()
    if (root == null) state.overlayStack.addAll(link.backStack)
    else {
        state.backStacks.getValue(root).run { popToBase(); addAll(link.backStack) }
        state.topLevelRoute = root
    }
}
```

`lock()` is already a no-op while covered. `unlock()` and `finishFirstRun()` pop the cover, then call a private `takePending()`, which places `state.pendingLink` if there is one and clears it. Remove the `waitingLinkTab` lines and the helpers listed under Removed. Rewrite the `openDeepLink` KDoc down to these rules: the newest link wins, a waiting link sits in no stack, and `place` is the only placement.

- [ ] **Step 5: Delete the launch types from `DeepLinks.kt`**

Remove `NavigationLaunch`, `TabLaunch`, `waitingLinkTab`, `tabStack`, `launchNavigation` and `tabLaunch`, and their now-unused imports (`AuthRoute`, `OnboardingRoute`). Keep `DeepLink`, `tabRoot()`, `toDeepLinkRequest`, `toLaunchLinkRequest` and `match`.

- [ ] **Step 6: Wire `MainActivity`**

Delete the `remember { launchNavigation(...) }` line. Replace `App`'s `launch: NavigationLaunch` parameter with `launchLink: DeepLink?` and `hasAccess: Boolean`. Inside `App`, call `rememberAppNavigationState(startRoute = RouteDestination.Home, topLevelRoutes = TopLevelRoutes, onCreated = { AppNavigator(it).launch(launchLink, hasAccess, isSessionActive) })`. The `LaunchedEffect(incomingDeepLink)` block stays as it is.

- [ ] **Step 7: The gate and first run read their wording from the slot**

In `EntryProvider.kt`, pass `pendingLink = { navigator.state.pendingLink?.pending }` to both `authEntries` and `onboardingEntries`. Each entry calls the lambda inside its content, so it reads snapshot state and recomposes when the slot changes. `AuthScreen` passes its new `pendingLink` parameter to `AuthContent(pendingLink = ...)` instead of `route.pending`. `OnboardingScreen` replaces its `route.pending` patch with the new parameter: keep the `Welcome` override, but take the value from `pendingLink`. Task 2 removes the override.

- [ ] **Step 8: Run the tests to verify they pass**

Run: `./gradlew :app:testPlayStoreDebugUnitTest --tests '*AppNavigatorTest*' --tests '*LaunchLinkTest*'`
Expected: BUILD SUCCESSFUL, 0 failures.

- [ ] **Step 9: Commit**

```bash
git add app feature/auth feature/onboarding
git commit -m "refactor(app): hold a waiting deep link in one pending slot"
```

---

### Task 2: Drop the link from the gate and first run routes

**Files:**
- Modify: `feature/auth/src/main/kotlin/de/davis/keygo/feature/auth/presentation/RouteDestination.kt`, `AuthEntries.kt`
- Modify: `feature/onboarding/src/main/kotlin/de/davis/keygo/feature/onboarding/presentation/OnboardingEntries.kt`, `OnboardingScreen.kt`, `OnboardingViewModel.kt`, `WelcomeContent.kt`, `model/OnboardingUiState.kt`
- Modify: `app/src/main/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigator.kt`, `app/src/test/kotlin/de/davis/keygo/app/presentation/navigation/AppNavigatorTest.kt` (`OnboardingRoute()` → `OnboardingRoute`)
- Test: `feature/onboarding/src/test/kotlin/de/davis/keygo/feature/onboarding/presentation/OnboardingViewModelTest.kt`

**Interfaces:**
- Consumes: Task 1's `pendingLink` parameters on the entries and screens.
- Produces:
  - `data class AuthRoute(val showBiometricPromptIfPossible: Boolean = true) : NavKey` (no `contentKey`)
  - `@Serializable data object OnboardingRoute : NavKey`
  - `fun OnboardingScreen(pendingLink: PendingLink?, onSuccess: () -> Unit)`
  - `OnboardingViewModel` without its `@InjectedParam onboardingRoute`
  - `data object OnboardingUiState.Welcome`
  - `internal fun WelcomeContent(pendingLink: PendingLink?)`

- [ ] **Step 1: Update `OnboardingViewModelTest`**

Remove the `route` parameter from the `viewModel()` helper. Delete the test at line ~117 that builds `OnboardingRoute(pending = ...)`. The test at line ~124 becomes `assertEquals(OnboardingUiState.Welcome, viewModel().state.value)`.

- [ ] **Step 2: Run it to verify it fails to compile**

Run: `./gradlew :feature:onboarding:testDebugUnitTest`
Expected: compilation errors on `Welcome` and the `viewModel` constructor.

- [ ] **Step 3: Remove the fields and the workarounds**

- `AuthRoute`: drop `pending` and `contentKey()`. In `AuthEntries.kt`, drop `clazzContentKey`.
- `OnboardingRoute`: becomes `data object`. Drop `ONBOARDING_CONTENT_KEY` and its comment, and `clazzContentKey`.
- `OnboardingViewModel`: drop the route parameter. The `Welcome` step emits `OnboardingUiState.Welcome`.
- `OnboardingScreen`: becomes `(pendingLink, onSuccess)`. Drop `parametersOf(route)` and the `viewModelState` override. Pass `pendingLink` to `WelcomeContent`.
- `WelcomeContent(pendingLink)`: update its preview.
- Fix the remaining `OnboardingRoute()` and `Welcome()` call sites (app navigator, the previews, `AppNavigatorTest`; `is OnboardingRoute` checks keep working on an object).
- Leave `AuthViewModel` alone: it keeps reading `authRoute.showBiometricPromptIfPossible`.

- [ ] **Step 4: Build everything that builds an `AuthRoute`, and run the tests**

Run: `./gradlew :app:testPlayStoreDebugUnitTest :feature:auth:testDebugUnitTest :feature:onboarding:testDebugUnitTest :feature:autofill:compileDebugKotlin :feature:credentials:compileDebugKotlin`
Expected: everything compiles. The only failure is the known `enabling biometrics creates an account enrolled for them and moves on`.

- [ ] **Step 5: Commit**

```bash
git add app feature/auth feature/onboarding
git commit -m "refactor(auth): read the waiting link from navigation, not the gate's route"
```

---

### Task 3: Verify on the physical phone

**Files:** none.

The user's phone is connected over wireless adb. It lists twice, so always pass the transport id: `ADB="$HOME/Library/Android/sdk/platform-tools/adb -t <id>"`, where `<id>` comes from `adb devices -l`. The debug app id is `de.davis.passwordmanager.debug`. The vault holds the user's real logins:
- Create, edit or delete no items, and never finish a server connection: stop at the Trust server / Connect server screen.
- Ask the user for each unlock (password or fingerprint), and do not store the password.
- Read UI state with `uiautomator dump`, which works on this phone.

- [ ] **Step 1: Build and install on the phone**

Run: `./gradlew installPlayStoreDebug` with only the phone attached, or `ANDROID_SERIAL=<serial>`.
Expected: BUILD SUCCESSFUL, installed on the phone.

- [ ] **Step 2: Cold-start invite**

Force-stop the app, then `$ADB shell am start -a android.intent.action.VIEW -d 'keygo://invite?s=https%3A%2F%2Fvault.example.org&c=7KQ2-M9XD-4HPA'`.
Expected: the gate reads "Unlock your vault to connect to this server". After the user unlocks, Connect server shows. Back then walks Account → Settings.

- [ ] **Step 3: A newer link while the gate is up**

Repeat Step 2 but do not unlock. Send `$ADB shell am start -a android.intent.action.VIEW -d 'otpauth://totp/Test:demo?secret=JBSWY3DPEHPK3PXP&issuer=Test'`.
Expected: the gate now reads the authenticator-code wording, and no second biometric prompt appears. After unlock the TOTP picker shows. Back out without assigning, then check that the Settings tab is at its root.

- [ ] **Step 4: Recreation while a link waits**

Turn on Don't keep activities (`$ADB shell settings put global always_finish_activities 1`). Send the invite as in Step 2, press Home while the gate is up, then reopen the app from Recents.
Expected: the gate still names the invite. After unlock, Connect server shows exactly once. Turn the setting off again (`... always_finish_activities 0`), even if a check failed.

- [ ] **Step 5: Invite under a live session**

With the vault unlocked, send the invite.
Expected: Settings → Account → Connect server opens straight away, with no gate.

- [ ] **Step 6: Refresh the graph**

Run: `graphify update .`
Expected: exits 0.
