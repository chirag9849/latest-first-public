# Changelog

## v0.1.0 - not released yet
- First public snapshot of Latest First.
- Re-sorts phone notifications so the newest is on top, and redraws them as stacks of cards.
- Groups chats by conversation, with a "Show N older notifications" button.
- A message buzzes only the first time, not again when an app posts it again.
- Helper apps ("proxies") that let each source app's notifications appear as separate stacks. Each helper is linked once by running its Setup screen (see the README).
- Spam filter, on by default: hidden promos and scam texts are kept for 7 days under "See hidden spam", where "Not spam" brings one back. A separate trial only records what stricter rules would hide.
- "Try it": made-up sample notifications from the app's main screen, and "Remove samples" to clear them.
- No internet permission. The README lists every permission and what the app stores.
- Public releases will carry a signed release build of the app (not debuggable); until the first one, build it from source (see the README).
- Unit tests for the spam rules on made-up notifications, run by CI.
- Helper scripts in `kit/` for building and installing the helper apps over adb (Windows, Git Bash).
