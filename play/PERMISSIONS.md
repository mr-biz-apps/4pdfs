# 4PDFs: permissions and Play declarations

Read from the 0.3.10 (13) merged manifest on 29 November 2026; the build re-checks it every
time. The release manifest has been byte-identical since 0.3.8 (11), checked by SHA-256 when
the instrumented test source set was added: the instrumented tests are
`androidTestImplementation` and reach no release.

4PDFs declares **no permissions of its own**. The build checks this: the
`checkForbiddenPermissions` task fails a build whose merged manifest gains a network or
storage permission, and prints what is declared. The manifest removes `INTERNET` and
`ACCESS_NETWORK_STATE`, which the ML Kit libraries would otherwise add.

| Permission | From | Why | Play declaration |
|---|---|---|---|
| `uk.mr_biz.fourpdfs.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | androidx core, automatically | a signature permission that keeps the app's own runtime receivers private | none |

No camera, storage, photos, location, contacts, microphone, notification, internet or
foreground-service permission. The camera and the photo picker are shown by Google Play
services' document scanner, which holds its own permissions; 4PDFs receives only the page
images the user keeps. Files go out through the system file picker (Storage Access
Framework), which needs no permission.

Nothing to declare under "Sensitive permissions" in Play Console. A build that adds any
permission breaks the privacy policy and the Data safety answers.
