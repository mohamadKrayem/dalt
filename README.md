# Dalt 𐤃𐤋𐤕

[![Latest release](https://img.shields.io/github/v/release/mohamadKrayem/dalt?label=release)](https://github.com/mohamadKrayem/dalt/releases/latest)
[![Release pipeline](https://github.com/mohamadKrayem/dalt/actions/workflows/release.yml/badge.svg?branch=main)](https://github.com/mohamadKrayem/dalt/actions/workflows/release.yml)
![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-3ddc84?logo=android&logoColor=white)
[![MIT license](https://img.shields.io/github/license/mohamadKrayem/dalt)](LICENSE)

**[Download](https://github.com/mohamadKrayem/dalt/releases/latest)** · **[How it works](https://dalt-app.netlify.app)** · **[Changelog](CHANGELOG.md)** · **[Contributing](CONTRIBUTING.md)**

Dalt blocks internet access on Android for the apps and sites you choose. It needs no root
and no account, has no ads, and sends nothing to any server of its own.

*Dalt* is the reconstructed name of the Phoenician letter 𐤃, usually explained as "door".

<p>
  <img src="docs/images/rules.png" width="240" alt="List of rules, each with its own switch">
  <img src="docs/images/apps.png" width="240" alt="Apps of one rule, with separate Wi-Fi and mobile data buttons">
  <img src="docs/images/setup-dark.png" width="240" alt="Permission pop-up in dark mode">
</p>

- **Apps:** block each app on Wi-Fi, on mobile data, or on both.
- **Sites:** block a whole site and its subdomains, in every app.
- **Rules:** group apps and sites into rules, and turn on one or several at a time.
- **Schedules:** let a rule apply only on certain days and hours, or pause it for a while.
- **Focus:** block chosen rules and apps for 25 minutes, 1 hour or 2 hours with one tap.
- **Time limits:** choose how long you want to use an app, or all apps of a rule together, each day. After that, they have no internet until midnight.
- **App control:** freeze apps so they can't run at all, many preinstalled ones included, and undo it at any time. No root and no computer, but it needs Android 12 and a short setup.
- **Activity log:** see which sites the apps you choose contact, how much data they use and what was blocked. It stays on your phone.
- **App permissions:** see which apps may use your camera, location or messages, and what is worth a look.
- **App lock:** protect Dalt and its tile with a password or fingerprint.
- **Quick Settings tile:** turn blocking on or off next to Wi-Fi and brightness. Hold the tile to switch single rules.

The [documentation](https://dalt-app.netlify.app) explains, with drawings, how it works behind the scenes.

## Install

You need a phone or tablet with Android 7.0 or newer.

1. On your phone, open the [latest release](https://github.com/mohamadKrayem/dalt/releases/latest)
   and download the file that ends in `.apk`.
   ([Direct download](https://br-frosty-dust-bhnmai9v.storage.c-10.eu-central-1.aws.neon.tech/dalt/latest/dalt.apk))
2. Open the downloaded file. The first time, Android asks you to allow installs from your
   browser or file manager. Allow it, then go back.
3. Tap **Install**. Google Play Protect may warn you, because the app doesn't come from the Play Store.
4. Open Dalt. A pop-up explains the permissions:
   - **VPN connection** (required): tap **Allow**, then accept Android's request. The "VPN" runs entirely
     on your phone; it is how Android lets an app filter traffic without root.
   - **Notifications** and the **Quick Settings** tile are optional.

   The button at the top right brings this pop-up back whenever you want to change something.
5. Tap **New rule** and choose what it blocks:
   - **Apps** tab: tap the Wi-Fi or mobile data icon next to an app. Red means blocked.
     Tapping the app's name switches both.
   - **Sites** tab: type a site such as `example.com`, or paste a link, and tap **Add**.
6. Go back and turn on the switch at the top. Each rule also has its own switch. If an app or site is in
   several rules, it is blocked as long as one of them is on.

To update, install the newer version over the old one. Your rules are kept.

### Check your download (optional)

Each release has a `.sha256` file. With both files in the same folder on a computer:

```bash
sha256sum -c dalt-1.2.0.apk.sha256
```

Official releases are signed with a certificate that has this SHA-256 fingerprint:

```text
e377fd5cbbc2776b39651b0630452794903c948ed60910f96a559f3d6f212f55
```

## Good to know

- Android allows one active VPN at a time, so Dalt can't run together with another VPN.
- Dalt passes on the traffic of logged apps. This uses some extra battery, and these apps can't reach IPv6-only services or devices on your local network.
- The app lock can't stop someone who can unlock your phone from force-stopping or uninstalling Dalt in Android's settings.
- A forgotten Dalt password can't be recovered.
- When Dalt is off, it leaves nothing behind: no tunnel, no background service, no notification.
- On Android 7.0 to 8.0, leave **Always-on VPN** and **Block connections without VPN** off in Android's VPN
  settings. On newer versions, Android doesn't offer them for Dalt.
- Sites are blocked as a whole. A single page can't be blocked, because HTTPS hides its address.
- Apps that use their own encrypted DNS can get around site blocking. App blocking isn't affected.
- While sites are blocked, lookups for other sites go to your network's DNS server unencrypted.
- If Android's **Private DNS** is set to a fixed provider, sites aren't blocked and the Sites tab says so.
- Blocked apps may still receive push notifications, which arrive through Google Play Services. App notifications can hold them back or remove them.
- While apps and sites are blocked at the same time, Dalt handles all traffic on the phone. This uses some extra
  battery, and finding devices on your local network, such as for casting, may not work.

## Build it yourself

You need JDK 17 or newer and the Android SDK.

```bash
./gradlew assembleRelease
```

The result is `app/build/outputs/apk/release/app-release.apk`, signed with your own debug key.
Android won't install it over an official release; uninstall that one first.

## Release a new version

1. Change `appVersion` in `gradle.properties`, for example to `1.2.0`.
2. Add a section `## 1.2.0` to `CHANGELOG.md`.
3. Push to `main`.

The [release workflow](.github/workflows/release.yml) tests and signs the app, uploads it to storage,
and creates the GitHub release `v1.2.0`. If the version already has a release, it only runs the tests.

It needs four repository secrets: `SIGNING_KEYSTORE_BASE64`, `SIGNING_PASSWORD`,
`NEON_ACCESS_KEY_ID` and `NEON_SECRET_ACCESS_KEY`.

## License

[MIT](LICENSE)
