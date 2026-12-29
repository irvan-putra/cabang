# cabang

Threaded (indented, collapsible) view for Delta Chat conversations. Prototype.

License: AGPL-3.0-only (see `LICENSE`). Third-party components keep their own licenses: see `THIRD_PARTY.md`.
Status and open items: `STATUS.md`.

The static browser view reads a chat export and shows reply branches like a forum thread. It does not change the imported chat, though its topic links are saved locally. The Android app is separate: its source includes a new-identity setup flow, live Delta Chat core I/O after setup, and quoted-reply sending. Those Android flows have not been run on a device or against a live account, so this checkpoint does not establish that they work at runtime.

The roadmap is the [Roadmap](#roadmap): one line per item, each pointing at its issue.

## What counts as a reply

- **Real reply**: the sender used Reply and the quoted message is in the loaded list
  (`quote.kind == "WithMessage"` in the Delta Chat JSON-RPC). Solid guide line. A quote that is only
  text (`JustText`) or points outside the list gives no parent.
- **Not a reply**: the `In-Reply-To` header / `parentId`. Delta Chat core fills it in with the last
  message of the chat when nothing is quoted (`src/chat.rs` in chatmail/core), so it records
  "what came before", not a choice. cabang ignores it by default.
- **Guess**: with "Guess branches" on, parentId and short time gaps group unquoted messages. These
  are drawn dashed and tagged "guess". Real quoted links are never replaced by guesses.
- A quote of a message missing from the export is shown as top-level with a note, not invented.

Message IDs in an export are local numbers of one account. cabang does not match anything across
devices.

## Reading on a phone

Indentation stops at 4 levels. Deeper branches show "Thread continues: N more" and open as their own
view (with a path back to the parent). Tap a guide line or `[-]` to collapse a branch.

## Use

Open `index.html` through any static web server (or GitHub Pages). It loads synthetic demo
conversations by default so the threaded view is visible right away; "Open export" loads your own
file instead and "Clear" empties the view. Files are read in the browser only.
`export_chat.py` writes an export from a copy of your own profile (untested against a real
account so far). Demo data is synthetic. `node test.mjs` and `node test_threading_fixture.mjs` run the tree tests (the second uses synthetic chats where only a real quote makes a branch).

## Limits

The static export view has no sending or live connection. The Android source includes quoted-reply sending via `quotedMessageId`, but that path has not been tested on Android or with a real account.

## Linking and merging topics

Real replies form the tree. Conversations often overlap, so you can also link any two messages
("link" on a message, then "link here" on another). Linked topics show as a merged group in
"Topics & links", and each message shows chips for its links. This is a layer on top: the reply
edges are never changed. Suggestions (keyword overlap between topics) are tentative, need your
tap, and can be dismissed. Unlinking archives; Undo reverses the last change. Links are saved on
this device under the account's identity hash, keyed by each message's portable RFC Message-ID
(not local numbers), with no message text. They can only attach to the identical message of the
same identity. Messages without a portable id cannot be linked. Links for imported files or for
an account without a stable identity stay in memory only.

## Android app (v0.3.2 test APK; not a release, not device-tested)

`android/` hosts this view in a WebView and embeds Delta Chat core 2.69.0 through Chaquopy
(`deltachat-rpc-client==2.69.0` plus the official arm64 `deltachat-rpc-server` from PyPI).

Build: `sh tools/fetch_core.sh` (downloads the core, checks its sha256 against PyPI), then
`cd android && gradle assembleDebug`. A debug build is signed with a throwaway key: test only. A signed test APK for v0.3.2 is
attached to the [v0.3.2 pre-release](https://github.com/irvan-putra/cabang/releases/tag/v0.3.2);
it is a test build published by hand, with no release notes, and it is not a release.
When a first release is cut, updates will be manual: install the latest APK over the existing
app; there is no in-app updater.

cabang keeps its own accounts directory and does not read another app's data or import its profile.
When there is no configured account, the app offers a button to create a new cabang identity on
nine.testrun.org on this phone. After setup, the core connects to that relay on later starts. Existing
Delta Chat accounts are not changed. This is not a live account-creation test or Android runtime proof.

Latest host checks: `node test.mjs` passed; Python unittest ran 10 tests, 0 skipped; Gradle tests passed (Bridge 13/13, Activity 6/6) and `assembleDebug` exited 0. The APK produced by the local build was not inspected, included here, or released. The manifest backup restrictions were checked. These host results do not establish Android runtime behavior.

`patches/cabang_setup.py` is an earlier prototype helper; current phone-side identity setup is wired in the Android app. The setup path and restart networking are not verified on an Android device.

Not tested on a device or emulator, with a real relay account, or by sending a real message. Account creation, backup of a configured account, and restart/network behavior remain unverified.

## Roadmap

Planned, not built yet.

- **Reply-threading revisit (planned).** Revisit reply threading against real conversations: what counts as a reply, guess branches, and topic linking. Deferred in early December 2026; due another look in mid-December. Tracked as issue #3.
- **Device and live-account verification, then a first release (planned).** The Android app's identity setup, live core I/O, quoted-reply sending and restart/network behavior are source-complete but unverified on a device or a real account. Run them, then cut a first signed release. No release yet: v0.3.2 is a signed test APK on a pre-release page, not a release. Tracked as issue #4.
- **Thread-reading pill (idea).** Reading a long thread is a pausable session. While a long thread is open or paused mid-read, show an Android 16 Live Update (promoted ongoing notification): the thread's topic as the status-bar chip, with one action that jumps back to where you stopped. It clears when you leave the thread and never nags about unread threads. Below Android 16 it degrades to the normal ongoing notification. Background: [Continue Reading pill](https://vanipy.com/kaji/continue-reading-pill/). Nothing built. Tracked as issue #5.
- **A thread you can see you are inside (planned).** Opening a thread shows a crumb back to the list and the message it answers, but nothing that names the topic, and a message seen outside its branch carries no sign that it answers an earlier one. A message that arrives without a quote starts a new top-level topic, so a reply that was sent flat looks the same as a deliberate new topic. Give the open thread a header naming it, and mark each message that answers an earlier one wherever it is seen outside its branch. Nothing built. Tracked as issue #6.
- **A message nested under the wrong topic (planned).** He reports that threads sometimes merge incorrectly, so a message ends up nested under a conversation it does not answer. The tree already records where each edge came from: a quote the sender chose is real, while `transport` (only In-Reply-To, which the core fills with the last message when nothing is quoted) and `guess` (a gap of ten minutes or less) are inferences, used only when grouping is on and drawn dashed. Those two are where a wrong merge can come from, and the tree counts them per kind. This is narrower than the reply-threading revisit above: that one decides what counts as a reply, this one is about an inferred edge being shown as a real one. Open: whether grouping keeps the inferred edges and marks them, or drops them and lets a reply sent flat start its own topic; what happens to a message already nested wrongly; and whether the thread header above is where the edge kind is shown. Nothing built. Tracked as issue #1.
- **Replying to part of a message (planned).** He needs to point into a specific part of a message and reply to that part, rather than only to the whole message. Today an edge exists only when a reply quotes a whole message, so there is nowhere to carry a range or a fragment. Open: how a partial reply is written so another client can read it, what the thread shows for a fragment inside a long message, and whether the overlay's link record keeps the fragment. Nothing built. Tracked as issue #2.
- **Topics you can rename, merge and move a message into (planned).** A topic has no name of its own: lists label it with the sender and the first 40 characters of the message that started it, so two topics on the same subject carry the same label, and a message that landed in the wrong topic cannot be moved. Merging exists already, in the overlay rather than in the tree: a link between two topics groups them in the Links panel, and every change can be undone (`overlay.js` `addLink`/`groups`/`undo`). What remains is a name you set and a way to move a message into a topic, both in the link layer, saved under the account's identity hash with no message text, reply edges unchanged, every change undoable. Tracked as issue #7.
- **Unread per topic (idea).** The static export writes no read state, so a file opened in the browser cannot say what is new. The Android app reads messages from the core, which also tracks which of them are new, and drops that when it builds the list. Show a dot or a count beside a topic with unread messages, clear it when the topic is opened, and mark where the new messages start when you open a topic that changed. Unread lives only in that list: the thread-reading pill above still stays quiet about unread threads. Nothing built. Tracked as issue #8.
- **Coverage on the JVM side, measured then gated (planned).** Measure the Android tests with JaCoCo first,
  then gate them with a ratchet that only rises, so a change that lowers coverage is red rather than
  noticed later. Nothing built. Tracked as issue #9.
- **Coverage on the browser side, measured (built).** `tools/coverage.mjs` opens the synthetic demo export
  in headless Chrome, collapses and expands the tree and opens the topics panel, and prints the ranges V8
  executed in the page's own scripts (91/182). The gate that reads the figure is not built. Tracked as
  issue #11.

- [#9 Coverage: measure the JVM tests first, then gate them with a ratchet that only rises](https://github.com/irvan-putra/cabang/issues/9)
- [#12 Mutation testing: mutmut, the gate and the first measurement](https://github.com/irvan-putra/cabang/issues/12)
- **The three questions, for anything that reads threads for you (idea).** Drawing an inferred reply edge as inferred answers the second of [Yoga's three questions](https://vanipy.com/kaji/ai-subset-software-engineering/) in the UI; the other two are whether a thread should be reconstructed by a machine at all and whether the reader ends up with more or less of the conversation. Tracked as issue #14.

## Related projects

- [Denyut](https://github.com/irvan-putra/denyut): a DeltaChat personal assistant bot with an Android app.

---

Built with AI assistance (Instinct and others). Not everything has been reviewed by Irvan.
