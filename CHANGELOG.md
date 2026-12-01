# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.4.1] - 2026-12-01

### Fixed

- Another app can no longer decide what the login screen says. The app's window is exported so that it can be
  launched and shared to, and the arguments of the intent that opened it reached the view models as their saved
  state: an app on the device could fill in the server to sign in to and the user name, in the real app on the
  real screen, and a password or token typed there went to whoever had chosen that server
- A share is taken as the content its sender grants access to, not as a file path. A path was read as the app
  itself, so a shared one could have named the app's own files for upload
- Releases are tagged again: merging the 0.4.0 release pushed `main` to the GitHub mirror and then stopped,
  because an annotated tag carries a tagger and the CI container had no git identity

## [0.4.0] - 2026-11-22

### Added

- The server's AI features, where the server has them enabled (`settings.ai_enabled` in
  `GET /api/ui_settings/`):
  - Editing a document: AI suggestions for its title, correspondent, document type, storage path, tags and
    created date, each applied to the form by tapping it and stored with the usual Save. What the model
    proposed sits in a card of its own tone, so that it does not read as another field to fill in
  - Chat about a document, or about every document you may view: the answer streams in as the model writes
    it, the headings, lists, emphasis and code it writes are rendered rather than shown as markup, and the
    documents it drew on are listed under it and open from there
  - The chat asks the server what it offers as the screen opens, so a chat that cannot be used says why
    before a question is written rather than after it is sent, and offers to try again
  - Both menus list the chat whichever the server answers — the side menu and the viewer's — dimmed only
    where the server has said it has no AI, and a tap says so. Where that could not be asked yet (started
    offline, say) the chat opens and says it there, where it can also be tried again

### Changed

- Development moved from the author's Gitea server to [Origin](https://origin.cursor.com): pull requests,
  reviews and CI are there, CI runs on CircleCI (`.circleci/config.yml`) instead of Gitea Actions, and merging to
  `main` pushes `main` and a new release tag to the GitHub mirror, where the release is still built and published

### Fixed

- A text field no longer jumps away from the keyboard as it opens: the app asked to draw edge to edge without
  telling the system to resize for the keyboard, so its insets reached the app late or not at all

## [0.3.0] - 2026-11-17

### Added

- Viewer: double-tap to zoom in and out; while zoomed in, one finger moves around the page and on through
  the pages; a scrollbar to drag through a PDF, and the page shown out of how many ("3 / 12")

## [0.2.0] - 2026-11-12

### Added

- Screenshots in the README
- `docs/index.md` (English) and `docs/index.ja.md` (Japanese): the app and the repository on one page, which can
  also be published with GitHub Pages (`docs/_config.yml`)

### Changed

- Switching between the tabs, including from the search field on the home screen, slides the screens sideways
  (they faded); the search field and the tab bar stay in place
- The side menu is narrower (80% of the screen width, at most 300dp), leaving room on the right to tap and close it
- README: the app is not on F-Droid yet and a listing there is planned; an app on F-Droid would be signed by
  F-Droid, so it and the APK on GitHub could not update each other
- The release procedure records that the F-Droid listing is on hold
- The acknowledgement of paperless-mobile no longer compares the two projects, and no longer names
  document versions, which the app does not implement

## [0.1.1] - 2026-11-10

### Added

- Screenshots for the F-Droid listing
- Demo build without a server, built locally only and not released (`./gradlew :app:assembleDemo`): a server
  built into the app with sample documents, labels and saved views; changes are kept in memory

### Fixed

- Monetary custom fields were rounded to whole numbers when the device's language uses a currency without
  decimals (e.g. Japanese: `EUR18.75` was shown as `€19`)
- The build declares only the `google()` and `mavenCentral()` dependency repositories, as F-Droid requires (the
  mirror the CI uses for Robolectric is added there only)

### Changed

- README: installation from the GitHub releases, and the signing certificate's SHA-256 for checking the APK

## [0.1.0] - 2026-11-10

### Added

- App name: paperless-android
- About screen (menu): version, copyright, license (GPL-3.0-or-later, no warranty), source code link, and the open
  source libraries in the app with their licenses and notices (generated at build time by AboutLibraries, offline;
  the build fails on a license that is not allowed, or on a library with a NOTICE file missing from the notices)
- README in English and Japanese, including acknowledgement of [paperless-mobile](https://github.com/astubenbord/paperless-mobile)
- License: GNU General Public License v3.0 or later
- This changelog
- Gradle project skeleton: `:app`, `:core:model`, `:core:network`, `:core:data`, and shared build logic
- Network security config: cleartext HTTP permitted, user-installed CA certificates trusted
- App data excluded from cloud backup and device-to-device transfer
- Network layer (`:core:network`) for the Paperless-ngx REST API v10
  - Sign in with username/password (including two-factor authentication codes) or an existing token
  - API version negotiation based on the server's `X-Api-Version` header
  - Server URL normalization, including installations under a sub path
  - Custom request headers and client certificates (mutual TLS); credentials are only sent to the configured server
  - Typed errors for HTTP, login, and network failures
- Label APIs: tags (with hierarchy), correspondents, document types, storage paths and custom fields
  - List (paged or all), get, create, update and delete
- Documents API: list with filters (tags, correspondent, document type, storage path, dates, ASN, inbox,
  custom field query), full-text search (text, title, advanced query, similar documents), get, update, delete
- Document files (thumbnail, preview, download, original) streamed with file name and type; notes;
  metadata, suggestions, history and the next archive serial number
- Document upload with metadata and progress; task list, lookup by task ID, waiting for completion, acknowledging
- Saved views: CRUD, conversion of their filter rules to a document query like the web UI, dashboard/sidebar visibility
- Bulk operations (correspondent, document type, storage path, tags, custom fields, delete, reprocess) and the trash
- Accounts: several accounts per device, switching, sign-out; tokens and custom header values encrypted with the
  Android Keystore
- Per-account TLS settings: a client certificate from the Android KeyChain (mutual TLS) and certificates
  (PEM or DER) trusted in addition to the device's trust store, e.g. a private CA or a self-signed certificate
- Offline cache (Room) of tags, correspondents, document types, storage paths, custom fields and saved views per
  account, refreshed from the server; changes are applied to the cache after the server accepted them, and the
  cache of an account is deleted when signing out
- Document lists paged from the offline cache (Paging 3): shown at once, refreshed from the server and loaded
  further while scrolling; edited documents are updated and deleted ones removed in every cached list
- Upload queue (WorkManager): files are copied into app storage and sent when a network is available, with
  progress, the server's processing result (document, duplicate or error), retry and removal
- Disk cache of document files (thumbnails, previews, downloads) per account, refreshed when a document changes,
  limited in size (least recently used first) and deleted when signing out
- Sign-in logic for the login screen (`:feature:login`): server URL check with a warning for plain HTTP,
  password or token, two-factor authentication codes, custom headers, client certificate and trusted
  certificates, errors by kind, and signing in again with an account's settings
- Theme like the Paperless-ngx web interface: white or black surfaces with its green accent
- Login screen with advanced settings for custom
  headers, a client certificate from the KeyChain and trusted certificate files; English and Japanese
- The app shows the login screen without an account (or when the active account must sign in again)
- Main screen: bottom tabs (documents, search), an inbox button at the top right of the documents (with the
  number of documents to check; hidden when the inbox is empty) and a menu (account, sign-out); document lists
  with large thumbnails, tags, pull to refresh, infinite scrolling and offline use
- In-app viewer: PDF pages scrolled vertically (images too); tapping shows the document's details with an edit
  button
- Editing a document: title, date, correspondent, document type, storage path, tags and archive serial number,
  with the server's errors per field and a confirmation before discarding changes
- Uploads screen (from the menu): each upload's state, progress, errors, retry and removal; a finished upload
  opens its document. Files are added with a button on the documents tab or shared from other apps
- Viewer actions: share the document's file with another app, open it in another app, save it to Downloads,
  and delete the document (moved to the trash, after a confirmation)
- Label management (from the menu): tags, correspondents, document types and storage paths; search, create,
  edit (name, automatic matching, tag color, inbox tag and parent, storage path template) and delete
- Saved views in the menu: each opens its documents with the view's filter and sort order
- Several accounts: add one from the menu (a login that can be cancelled) and switch between them; an account
  that must sign in again can be left for another one
- Document details: notes (add and delete) and custom field values, shown by type (options, dates, money, ...)
- Trash (from the menu): restore deleted documents, delete them permanently or empty the trash
- Pinch to zoom in the viewer (two fingers move the zoomed page)
- Viewer: tapping the document switches to full screen; search within the document (on PDF pages with the
  matches highlighted on Android 15+, otherwise in the document's text)
- Viewer: scrolling down hides the bars (full screen), scrolling up shows them; the search is in the menu (⋮);
  page search also on Android 12–14 with the updated PDF renderer; screens slide in and out alike for the back
  button and the back gesture
- The lists' top bars and tabs belong to their screens, so the back gesture shows the screen underneath with them
- Long press on a document in a list: a menu to edit, share, open in another app, download or delete it
- Home tab (shown first): the saved views of the web interface's dashboard, each with its first documents
- Search field on top of the home and documents tabs (the search tab is gone): text search, order, and filter chips
  (tags, correspondent, document type, storage path, created date) from the button inside the field's right end
- Scanning with the camera (CameraX): pages taken one after another, checked (turned, reordered, removed,
  enhanced for documents) and uploaded as one PDF; several picked images can be put together the same way
- Scan pages can be trimmed by their four corners (straightening paper photographed at an angle); after
  uploading a scan its progress is shown, and a line under the search field shows uploads still running

### Changed

- App icon: a sheet of paper with lines of text on the Paperless green (with a themed monochrome version);
  store icon for F-Droid in `fastlane/metadata/android/en-US/images/icon.png`
- README: the GitHub repository is a mirror (development on the author's Gitea); the goals became a list of
  features. F-Droid store texts (English, Japanese) in `fastlane/metadata/android/`

[Unreleased]: https://github.com/naoya0117/paperless-android/compare/v0.4.1...HEAD
[0.4.1]: https://github.com/naoya0117/paperless-android/compare/v0.4.0...v0.4.1
[0.4.0]: https://github.com/naoya0117/paperless-android/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/naoya0117/paperless-android/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/naoya0117/paperless-android/compare/v0.1.1...v0.2.0
[0.1.1]: https://github.com/naoya0117/paperless-android/compare/v0.1.0...v0.1.1
[0.1.0]: https://github.com/naoya0117/paperless-android/releases/tag/v0.1.0
