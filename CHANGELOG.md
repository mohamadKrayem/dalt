# Changelog

Versions follow [semantic versioning](https://semver.org). The release pipeline
publishes the section that matches `appVersion` in `gradle.properties`.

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
