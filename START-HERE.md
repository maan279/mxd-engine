# Start here

You will put this project on GitHub, let GitHub build the app, install it, and then let Claude Code in Termux do the rest.

Run steps 1 to 5 in the **normal Termux shell**, not inside Claude Code. Use the same Termux shell you used for MasterDM.

## 1. Tools

```
pkg install -y git gh unzip openjdk-21 python coreutils
```

## 2. Unzip

```
cd ~
unzip ~/storage/downloads/mxd-engine.zip
cd ~/mxd-engine
```

If your browser saved the zip somewhere else, change that path.

## 3. Create the GitHub repository

If `gh auth status` says you are not logged in, run `gh auth login` first.

```
git remote remove origin 2>/dev/null
gh repo create mxd-engine --public --source=. --remote=origin
```

## 4. Make your signing key

Do this **before** the first build. Android only updates an app that is signed with the same key.

```
bash scripts/make-keys.sh
```

Then copy the folder `~/mxd-engine-keys` somewhere private. Never share it.

## 5. Build and install

```
git push -u origin main
gh run watch
```

The first build takes longest. When it says the run succeeded:

```
bash scripts/install.sh
```

If you installed the test APK from the chat, uninstall it first. It has a different key.

Open **MXD Engine**, tap **Start engine**, and wait. The first start is the slowest.

## 6. Hand over to Claude Code

```
cd ~/mxd-engine
claude
```

Then paste this:

> Read CLAUDE.md completely. Do phase 1: check the installed app on this phone with scripts/debug.sh, start the engine, fix whatever stops it, and work down the phase 1 list. Push fixes to GitHub, wait for the build, install it and check again until phase 1 passes. Ask me before anything that flashes, loads kernel modules, changes system settings or restarts the phone.

When phase 1 passes, tell it: `Start phase 2`.

## If a build fails

Inside Claude Code, say: `The GitHub build failed. Look at the log with gh run view --log-failed and fix it.`
