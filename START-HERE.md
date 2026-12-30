# Start here

Claude Code in Termux does the work. You download, paste one prompt, and answer when it asks.

## 1. Put the files in place

Download `mxd-engine.zip` and move it to a folder called **MXD Engine** in your Downloads. The other files are optional.

## 2. Open Claude Code

In Termux, in your **normal user**, not a root shell:

```
cd ~
claude
```

Use the same Termux where you built MasterDM, because GitHub is connected there. Claude Code uses root only when it needs it, through `su`.

## 3. Paste this prompt

```
Set up and finish my MXD Engine project. My phone is rooted.

The project is in mxd-engine.zip, in a folder called "MXD Engine", probably in ~/storage/downloads. Find it. If a ~/mxd-engine folder already exists from an older package, show me what is in it and ask before you replace it. Unzip the project to ~/mxd-engine and work there.

Read CLAUDE.md completely, then README.md, and follow them. Do everything yourself, from start to finish:

1. Check that git, gh, unzip, openjdk-21, python, coreutils and curl are installed, and install what is missing with pkg. Check that gh is logged in. If it isn't, tell me the one command to run.
2. Create a public GitHub repository called mxd-engine in my account from this project. If one exists already, ask me.
3. Run scripts/make-keys.sh before the first build, and remind me to back up ~/mxd-engine-keys.
4. Push, watch the GitHub build, and fix it until it passes.
5. Install the app with scripts/install.sh. If an older MXD Engine is signed with another key, ask me before you uninstall it.
6. Do phase 1 of CLAUDE.md: get the engine running on this phone through root, find and fix what stops it, and work through the whole list. For every fix: push, wait for the build, install, check again.
7. Then do phase 2, one feature at a time, in the same way.

Ask me first, every time, before you: change or flash a partition, load a kernel module, install a root module, change a phone setting, restart the phone, or delete the app's data. Never flash a kernel. Everything else that CLAUDE.md allows, just do.

Tell me when I have to tap something on the phone, such as the root question. Keep PROGRESS.md in the project up to date with what works, what doesn't and what is next, so a new session can continue. Never show or commit my keys or the engine token. Only say something works after you have tested it on this phone.
```

When Claude Code asks for permission to run something, read it and allow it if it matches the list above.

## Later sessions

```
cd ~/mxd-engine
claude
```

Then say: `Read CLAUDE.md and PROGRESS.md and continue.`

## To remove everything

Stop the engine in the app and uninstall it. Nothing was changed outside the app, so nothing is left behind.
