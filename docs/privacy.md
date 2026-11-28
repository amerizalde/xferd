# Privacy Policy — xferd

**xferd does not collect, transmit, or sell any personal data.**

- xferd is an offline, on-device file & media server. All file listings, media
  indexes, clipboard items, and app lists are read from your device's own
  Android content providers and served **only** on your local network (LAN)
  while you explicitly keep the server running.
- Nothing leaves your device except the HTTP responses you yourself request
  from a browser on the same network. When you stop the server, the network
  surface disappears entirely.
- The app contains **no analytics, no tracking, no ads, no accounts**.
- Optional donation stats: the main screen can show the donation wallet's
  public balance by querying the public mempool.space API. This sends only a
  standard HTTP request (no device identifiers, no IP-targeting data beyond
  normal internet routing). This can be disabled in app settings; disabling it
  removes all external network calls from the app.
- The app requests broad file/media access (`MANAGE_EXTERNAL_STORAGE`) solely
  so the local browser view can show your files. You grant it, you revoke it —
  Android's system settings always control this.

Source code: https://github.com/amerizalde/xferd (Apache-2.0).
Questions: open an issue on the repository.

Last updated: 2026-11-28
