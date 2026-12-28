# How to make this yourself

Don't tap. Just say it. And if you'd rather not take our word for any of it, build the whole thing
yourself.

Thumbwire is two pieces, and both are in this repository. (One extra isn't: "Hey Thumbwire", the
wake word in the official app. Yours does everything else.)

1. **The app** runs on your Android phone. It reads the screen, taps and types when Claude asks,
   and hides codes and card numbers before anything leaves the phone.
2. **The relay** is a small server that passes Claude's requests to your phone and the answers
   back. Your phone calls out to it, so nothing on the internet can call in.

You can build only the app and keep using the public relay, or run both, so nobody else's server
sits between your phone and Claude.

| You want | Do |
|---|---|
| Your own app, public relay | Parts 1, 3 and 4 |
| Your own app and your own relay | Parts 1 to 4, in order |

## What you need

- A computer with Linux or macOS. On Windows, use WSL and follow the Linux steps.
- An Android phone with Android 11 or newer.
- A Claude plan that supports custom connectors, or a ChatGPT plan that allows custom MCP servers
  ([ChatGPT's steps](README.md#with-chatgpt)).
- For your own relay: a domain name (about $10 a year) and a small Linux server (about $5 a month).

No Gradle, no root, no USB debugging.

## Part 1: Get ready to build

1. Install a JDK (17 or newer), `git` and `zip`. On Ubuntu 22.04 or newer, or Debian 13:

   ```sh
   sudo apt install openjdk-21-jdk git zip
   ```

2. Install the Android SDK. The easy way is [Android Studio](https://developer.android.com/studio):
   open its *SDK Manager*, and tick *Android 15 (API 35)* under *SDK Platforms* and build-tools
   *35.0.1* under *SDK Tools* (turn on *Show Package Details* to see that number).

   Prefer a terminal? With Google's
   [command-line tools](https://developer.android.com/tools/sdkmanager) installed:

   ```sh
   sdkmanager "platforms;android-35" "build-tools;35.0.1"
   ```

   Google asks you to accept its licence either way.

3. Get the code:

   ```sh
   git clone https://github.com/clearlyCoding/thumbwire.git
   cd thumbwire
   ```

   That's the latest finished version.

Building with the public relay? Skip to Part 3.

## Part 2: Run your own relay

Why bother: a relay handles the traffic in readable form, screen contents included. With your own,
the person running it is you.

1. **Get a server.** Ubuntu 24.04, 1 CPU and 1 GB of memory is plenty. Note its public IP address.
   If your host has its own firewall, allow TCP ports 22, 80 and 443.
2. **Point your domain at it.** Add an `A` record for `relay` with the server's IPv4 address, and
   an `AAAA` record if it has IPv6. On Cloudflare, choose *DNS only* (grey cloud); its proxy would
   block Claude.
3. **Install it.** On the server, with your own domain and an email address for abuse reports (it's
   shown on the relay's page):

   ```sh
   curl -fsSL https://raw.githubusercontent.com/clearlyCoding/thumbwire/main/relay/install.sh \
     | sudo bash -s -- relay.yourdomain.com abuse@yourdomain.com
   ```

   The script builds the relay from this repository, gets an HTTPS certificate from Let's Encrypt,
   sets up the firewall and automatic security updates, and starts it. It's meant for a fresh
   server with nothing else on it. You're piping a script into `sudo`, so
   [read it first](relay/install.sh).
4. **Check it.** This should answer with the number of connected phones, which is 0 for now:

   ```sh
   curl https://relay.yourdomain.com/healthz
   ```

5. **Tell the app about it.** In `app/assets/relay.json` on your computer, change `default_host`:

   ```json
   "default_host": "relay.yourdomain.com"
   ```

To update the relay later, run the install command again. Blocking an address, reading the log and
running it behind another web server are in [relay/README.md](relay/README.md).

If you changed the relay's code, the install script won't pick that up: it downloads this
repository. Put your fork's address in the script's `REPO=` line and run your copy instead.

## Part 3: Build the app

1. Say where the Android SDK is, then build:

   ```sh
   export ANDROID_HOME=~/Android/Sdk          # on a Mac: ~/Library/Android/sdk
   app/build.sh
   ```

   Your app is `app/build/thumbwire.apk`.

2. **Back up your signing key.** The first build makes one at `~/.thumbwire/dev.keystore`. Android
   accepts an update only if it's signed with the same key, so lose it and you'll be uninstalling
   and setting up again. Never put it in a public repository.

3. **Install it.** If the official Thumbwire is on the phone, uninstall that first; the two are
   signed with different keys. Copy the APK to the phone any way you like, open it, and allow
   installing unknown apps when Android asks.

## Part 4: Connect Claude

You lead. Claude helps.

1. Open Thumbwire, tap *Let Claude help* and follow its steps. If the accessibility switch is grey,
   that's Android being careful with apps installed from a file: the app shows you the way through.
2. On *Connect Claude*, tap *Copy my link*. With your own relay it starts with
   `https://relay.yourdomain.com/p/`. **That link is the key to your phone. Don't share it.**
3. On claude.ai's [connectors page](https://claude.ai/customize/connectors), tap *Add*, *Custom*,
   then *Web*. Name it `Thumbwire`, paste the link and choose *No sign in*.
4. Open Thumbwire in [your connectors](https://claude.ai/customize/connectors/yours) and set its
   tools to *Always allow*, or Claude asks before every single tap.
5. In a new chat, turn on Thumbwire in the tools menu and ask: *"What's on my screen?"*

If Claude describes your screen, you made this yourself. Your thumbs can take the day off.

The [README](README.md#quick-start) has these steps in more detail, the optional skill that makes
Claude better at phone work, and [fixes for common problems](README.md#troubleshooting).

## Make it yours

| To change | Look in |
|---|---|
| What Claude is told about the phone and each tool | `app/assets/tools.json` |
| Which apps Claude sees as labels only (banking, health and so on) | `app/assets/sensitive_apps.json` |
| What gets hidden: codes, card numbers, IDs | `app/src/dev/phonebridge/app/bridge/Redactor.java` |
| The tools themselves | `app/src/dev/phonebridge/app/bridge/` |
| The app's screens | `app/src/dev/phonebridge/app/MainActivity.java` |
| The name under the icon | `app/res/values/strings.xml` |
| The relay | `relay/relay.go` and `relay/main.go` |

After you change the tools' wording, Claude asks for approval again: set *Always allow* once more.

If you touch the hiding rules, run their test. It needs only the JDK:

```sh
mkdir -p /tmp/rt
javac -d /tmp/rt app/src/dev/phonebridge/app/bridge/{MaskVault,Redactor}.java app/test/RedactorTest.java
java -cp /tmp/rt RedactorTest app/test/redaction_corpus.json
```

If you touch the relay, run its tests. They need [Go](https://go.dev/dl/) 1.26 or newer:

```sh
cd relay
go test ./...
```

## Sharing what you made

The code is MIT licensed: use it, change it, pass it on. Keep the `LICENSE` file and
`THIRD_PARTY_NOTICES.txt` with it. If other people use your relay, tell them you run it, because
you could see what passes through.
