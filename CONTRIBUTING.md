# Contributing to Dalt

Bug reports, ideas and pull requests are welcome.

- **Bugs and ideas:** open an [issue](https://github.com/mohamadKrayem/dalt/issues/new/choose).
- **Larger changes:** open an issue first, so we can agree on the approach before you spend time on it.

## Code

[How Dalt works](https://dalt-app.netlify.app) explains the design and which file does what.
You need JDK 17 or newer and the Android SDK. Before you open a pull request, run:

```bash
./gradlew testDebugUnitTest lintDebug assembleRelease
```

Unit tests can't reach Android's VPN. If you change the tunnel, the relay or the network
switching, also try it on a phone or an emulator.

Dalt stays small on purpose: no trackers, no ads, no account, and as few dependencies as possible.

By contributing, you agree that your work is published under the [MIT license](LICENSE).
