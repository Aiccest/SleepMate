# Window focus probe (debug only)

This experiment is deliberately isolated from the production protection path.

- The AccessibilityService exists only in `app/src/debug`; it is absent from the release manifest and release APK.
- The debug application ID has the `.focusprobe` suffix, so it installs alongside the signed production app without replacing it or sharing its app data.
- The probe records only the event type, window ID/type, window package name, and Android's `isFocused()` / `isActive()` values. It does not read view text or inspect app content.
- It does not feed `ProtectionService`, UsageEvents decisions, notifications, or sleep-protection behavior.
- Android requires the user to explicitly enable the debug service in Accessibility settings. No service is enabled automatically.

## Device test

1. Install the artifact `SleepMate-window-focus-probe-debug` from the matching Actions run.
2. Open the debug SleepMate app, enter **运行日志**, and enable the log switch.
3. In Android Settings → Accessibility, enable **窗口焦点验证（仅 Debug）** under downloaded/installed services.
4. Reproduce each split-screen sequence, pausing briefly after each operation:
   - Selected app above, then cover it with the unselected app.
   - Selected app below, then cover it with the unselected app.
   - Reverse the two apps, wait until the split ratio is beyond half, then cover the selected app with the unselected app.
5. Repeat the sequences several times, including tapping each visible app to change the interaction focus.
6. Return to the debug app's **运行日志** and copy the records beginning with **窗口焦点验证**.

## How to interpret

Compare the real app being interacted with against:
- `focusedPackages`: packages whose windows Android reports as focused.
- `activePackages`: packages whose windows Android reports as active.
- `windows`: per-window package, ID, type, focused, and active flags.

A useful signal must consistently follow the app the user actually interacts with across all three sequences. If MIUI reports both windows active, reports no focused window, or leaves the flag on the covered app, record that as a limitation rather than inventing a heuristic.

This is a feasibility probe, not a claim that Accessibility window focus is a guaranteed top-resumed or topmost-window API. The result must be checked on the target MIUI device before considering any production integration.
