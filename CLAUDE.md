# Working on Dalt

## Before every push

The documentation website, https://dalt-app.netlify.app, explains how the app works.
Its source is the separate private repository `mohamadKrayem/dalt-website`.

For **every** change pushed here, however small:

1. Read `content/index.md` of the website and compare it with the change.
2. If anything there is now wrong, missing or outdated (text, figures, tables,
   screenshots), update the website in the same piece of work.
3. Say in the summary whether the website changed, or why it did not need to.

Never document something that the code doesn't do. Check each claim against the source.

## Checks

    ./gradlew testDebugUnitTest lintDebug assembleRelease

Changes to the tunnel, the relay or the network switching also need a run on an
emulator or a phone: unit tests can't reach Android's VPN.

## Releasing

Change `appVersion` in `gradle.properties`, add the same version to `CHANGELOG.md`,
and push to `main`. The pipeline does the rest.
