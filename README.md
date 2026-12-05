# Terminal

A terminal emulator app for Android with a full set of Termux-style commands — **no root required**. Every command runs inside the app's own sandbox, so it works on any phone straight after install.

## Install

1. Download `Terminal-1.0.apk` from the [Releases](../../releases) tab.
2. Open the APK on your Android 7.0+ device (allow "install unknown apps" if asked).
3. Launch **Terminal** and type `help`.

## What's inside

Built-in commands (implemented in the app itself):

- **Shell & session:** `help` `man` `history` `alias` `unalias` `clear` `exit` `true` `false`
- **Files & directories:** `cd` `pwd` `ls` `stat` `du` `tree` `find` `realpath` `readlink` `ln` `touch` `mkdir` `rmdir` `rm` `cp` `mv` `cat` `head` `tail` `wc` `chmod`
- **Text & data:** `echo` `printf` `seq` `grep` `sort` `uniq` `cut` `tr` `rev` `diff` `cmp` `base64` `md5sum` `sha1sum` `sha256sum`
- **System & environment:** `whoami` `id` `groups` `uname` `hostname` `date` `uptime` `cal` `free` `env` `export` `unset` `printenv` `which` `type`
- **Network:** `wget` `curl`
- **Termux-style extras:** `pkg` `apt` `termux-info` `termux-setup-storage` `termux-open` `open` `termux-battery-status` `su`

Anything not built in (for example `ping`, `ps`, `top`, `df`, `getprop`, `tar`) is passed to the system shell, so the familiar Android toybox tools work too. Pipes, redirection and `&&` chains are supported through the system shell.

## Building from source

### Android Studio

Open the project root in Android Studio and build the `app` module.

### Command line (no Gradle)

With JDK 11+ and an Android SDK containing `platforms;android-34` and `build-tools;34.0.0`:

```bash
ANDROID_SDK=/path/to/android-sdk ./scripts/build_apk.sh
```

The script compiles resources with `aapt2`, Java sources with `javac`, dexes with `d8`, then zipaligns and signs `Terminal-1.0.apk`.

## Notes

- Your home directory is the app's private storage; run `termux-setup-storage` to create `~/storage/shared`.
- `su` is intentionally unavailable: the whole point of this terminal is that it never needs root.
