# Changelog

## 0.2.0
- Fix: the volume key used as push-to-talk no longer also changes the volume.
  `onKeyEvent` now answers instantly from cached state, consumes DOWN, every repeat and the
  matching UP consistently, and does the clicking asynchronously.
- New setting "Lock volume while PTT is held" (default on): snapshots VOICE_CALL/MUSIC volume on
  press and restores it on release or if it changes during the hold.
- Key handling decisions (consumed / passed through, volumes before/after) are logged in the in-app log.

## 0.1.0
- Initial release: volume-key, overlay and power-button (via Shizuku) push-to-talk for Grok Bot voice chat.
