# Persistent APK test signing v1

Eye Tools and Puck Wireless Bridge formerly used ephemeral runner debug keys. Identical versionCode values are not proof of update compatibility.

## Storage and trust boundary

The repository is public. No private keys, passwords or encoded keystores are committed. GitHub environment `apk-test-signing` holds four encrypted secrets:

- `APK_EYE_TEST_KEYSTORE_B64`, `APK_EYE_TEST_PASSWORD`
- `APK_BRIDGE_TEST_KEYSTORE_B64`, `APK_BRIDGE_TEST_PASSWORD`

Each app has a separate RSA-3072 PKCS12 test key; these are not production or Play signing keys. The environment permits only main and integration/eye-tools-puck-compat branch refs, requires approval by Superl3, and disables admin bypass. Ordinary PR and push builds never receive the environment secrets. Manual signing is opt-in, requires the source build/test/boundary checks to pass, and runs on a separate runner without checking out or executing application source. The signer downloads the exact artifact of that run, validates its hash and revision, signs it, verifies the pinned certificate and compares the APK badging. Only the APK and nonsecret evidence are uploaded. Signing actions are pinned to commit SHA. A failed/missing signing secret must fail the signing job, not silently fall back to a debug key.

| App | Alias | Expected certificate SHA-256 |
| --- | --- | --- |
| Eye Tools | eye-test | 0414713f641b154f14fefbb0c1f2dcd6e979afc8eff1630749f0aa723a76fd1b |
| Bridge | bridge-test | b6c27ab2cb33a8fe0da94eea109011b0890c0f8b4c569c2ba176d24507239136 |

## Build and approve

From the repository's Actions page, choose Eye Tools Android CI or Puck Wireless Bridge, Run workflow, select the reviewed integration branch (or main after explicit integration), enable stable_test_signing. Or:

```sh
gh workflow run android-ci.yml --repo Superl3/S3XRealOneProTool --ref integration/eye-tools-puck-compat -f stable_test_signing=true
gh workflow run puck-wireless-bridge.yml --repo Superl3/S3XRealOneProTool --ref integration/eye-tools-puck-compat -f stable_test_signing=true
```

After inspecting the exact run's source revision and workflow, the owner approves the pending apk-test-signing deployment. Download the artifact named eye-stable-test-<SHA> or bridge-stable-test-<SHA>, not the ordinary debug APK. Verify signing-evidence.json and APK SHA-256. This is a test build, still subject to device acceptance.

## Migration / backup

Existing devices signed with an unrelated debug key will reject the first update. Do not uninstall, clear data or bypass Android signature checks. Obtain the old matching key if available; otherwise use a separately approved backup/migration or a deliberate clean test installation. Subsequent APKs signed with the same new per-app key should support data-preserving updates, subject to version and device policy; verify on the actual device.

The owner PC has a separate encrypted PKCS12 backup with per-key passwords protected by Windows current-user DPAPI in the authorized ShubiWorkspace signing directory. Actions Secrets are write-only through normal GitHub UI/API; they are not a general-purpose retrievable backup. DPAPI recovery requires the same Windows user/profile. Do not print, export or commit secret values. Arrange an owner-controlled offline portable encrypted backup before relying on a single PC or GitHub account. Never rotate or replace the pinned keys casually; signing identity is an update contract.

No device connection is required to run CI or the signing job. Initial owner approval and physical migration/retest remain separate gates.

## 2026-12-07 first approval failure

Owner-approved runs 47776745357 and 47776750976 passed the build and input-provenance jobs but failed before key decoding: both signing environment variables were empty in the dynamically indexed reusable workflow. The exact cause of the empty values is not independently established. Replace that indirection with direct environment-bound signing jobs and literal app-specific Secret references. The same approval rules, separate fresh runner, artifact identity checks, pinned certificates and fail-closed behavior remain; no key replacement or secret export. Fresh workflow dispatch and approval are required to verify the correction.
