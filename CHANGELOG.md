# Changelog

Versions follow [semantic versioning](https://semver.org). The release pipeline
publishes the section that matches `appVersion` in `gradle.properties`.

## 1.6.0

- **App control:** freeze apps so they can't run at all, and undo it at any time. This also works for
  many preinstalled apps. It needs Android 12 or newer and a connection to Android's
  Wireless debugging.
- **Focus:** block chosen rules and apps for 25 minutes, 1 hour or 2 hours. A chosen rule applies
  during the focus even if it is off, paused or outside its schedule.
- **Time limits:** choose how long you want to use an app each day, or all apps of a rule together.
  Dalt tells you when less than 5 minutes are left, and then blocks them until midnight. You can add
  5 more minutes.
- **How long you used each app** today and in the last 7 days. This needs Android's "Usage access",
  which Dalt asks for only when you open **Time limits**.
- **Activity:** choose all apps of a rule for the log at once.

## 1.5.1

- **Installs from a browser again:** Google Play Protect blocks downloaded apps that can ask for
  notification access, as versions 1.4.0 and 1.5.0 could.
- **App notifications removed:** this feature needed that access. All notifications arrive as usual
  again. Dalt deletes the saved notification history and your choices for this feature.

## 1.5.0

- **Schedules:** let a rule apply only on the days and hours you choose, also past midnight.
- **Pause:** stop a rule for 15 minutes or 1 hour, in the app or in the panel of the Quick Settings tile.
  It comes back by itself.
- The app and the notification show when a rule starts or ends next.

## 1.4.0

- **App notifications:** choose for each app whether its notifications arrive right away, in batches at
  set times, or never. Calls, alarms and music always get through. Batches need Android 8 or newer.
- **Notification history:** search what arrived, even after you swiped it away. Off until you turn it
  on, and stored only on your phone.
- **App permissions:** see which apps may use your camera, location, messages and more, and which of
  these are worth a look.

## 1.3.0

- **Activity log:** choose apps and see which sites they contact, how much data they use and what was
  blocked. Works with or without blocking an app. **Details** shows every connection and exports it.
- **Blocked list:** see which rule stopped a request, and allow the app or site from there.
- **Saved logs:** see what is stored and delete it, by site, by app or all at once. Logs stay on your
  phone and are deleted after 7 days, or after 1 or 30 if you prefer.
- **More reliable:** if Android ends Dalt and forgets to restart it, blocking comes back within about
  15 minutes instead of only when you open the app.

## 1.2.0

- **App lock:** protect Dalt with its own password, and optionally a fingerprint. It covers the app,
  the Quick Settings tile and the panel behind it. Blocking keeps running while Dalt is locked.
- **Landscape:** buttons no longer slip under Android's navigation bar.

## 1.1.0

- **Rules:** group apps and sites into as many rules as you like, and turn on one or several
  at a time. Your list from 1.0.0 becomes "Rule 1".
- **Quick Settings tile:** tap it to turn blocking on or off, hold it to switch single rules.
- **Permission pop-up:** explains each permission, asks for it, and leads to where you can change it.
- **Off means off:** Android no longer offers "Block connections without VPN" for Dalt, which could
  cut off the whole phone while Dalt was off (Android 8.1 and newer). Switching off and on quickly is
  reliable, and blocking resumes after a force stop once you open Dalt.

## 1.0.0

First public release.

- Block any app on Wi-Fi, on mobile data, or on both.
- Block whole sites, including their subdomains, in every app.
- Resume blocking after a restart.
- Light and dark themes.
