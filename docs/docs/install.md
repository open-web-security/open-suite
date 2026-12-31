---
layout: default
title: Install
description: How to install the OSERT Suite AppImage, macOS disk image or Windows ZIP, with platform requirements and startup troubleshooting.
nav_order: 4
lead: One download per platform, with the Java runtime, scan engine and testing browser already inside.
---

# Install

Every release is one self-contained download. The Java runtime, ZAP scan engine and Chromium testing browser are bundled, so there is nothing to install alongside it and nothing is fetched later when you use a release package.

Get the files from the [download page]({{ site.baseurl }}/download/) or from the [GitHub releases](https://github.com/osert-org/osert-suite/releases/latest). The permanent download links use `/releases/latest/download/<asset>` and always serve the newest release; see [Verify a download]({{ site.baseurl }}/docs/verify/) for how to check which release a link currently resolves to.

## Supported platforms and packages

| Platform | Package | Asset | Requirements |
|----------|---------|-------|--------------|
| Linux x86-64 | AppImage | `osert-suite-linux-x64.appimage` | glibc 2.25 or newer |
| macOS 12 or later, Apple Silicon | Disk image | `osert-suite-macos-arm64.dmg` | Apple Silicon (arm64) |
| macOS 12 or later, Intel | Disk image | `osert-suite-macos-x64.dmg` | Intel (x86-64) |
| Windows 10 or 11, 64-bit | Portable ZIP | `osert-suite-windows-x64.zip` | 64-bit Windows |
| Linux ARM64 | AppImage | `osert-suite-linux-arm64.appimage` | The distribution's Chromium and chromedriver, the same version |

There are **no 32-bit release builds**. The code is portable Java, but the packaged runtime and browser are pinned per platform. The Linux ARM64 AppImage (`osert-suite-linux-arm64.appimage`, or built from source with `./package-appimage.sh`) carries the runtime and the scan engine but no browser, since no Chromium snapshot is built for ARM64 Linux: install the distribution's Chromium and its driver (for example `chromium` and `chromium-driver` on Debian), and OSERT Suite uses those.

## Linux (AppImage)

Download `osert-suite-linux-x64.appimage`. Linux does not run a freshly downloaded file until you allow it, so mark it executable first.

With the file manager, no terminal needed:

1. Right-click **osert-suite-linux-x64.appimage** and choose **Properties**.
2. On the **Permissions** tab, tick **Allow executing file as a program**.
3. Close the dialog and double-click the file to launch OSERT Suite.

Or from a terminal:

```sh
wget https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-linux-x64.appimage
chmod +x osert-suite-linux-x64.appimage
./osert-suite-linux-x64.appimage
```

Nothing is installed, and the browser and engine are inside the AppImage. It runs across mainstream distributions because the bundled runtime is built against an old glibc.

## macOS

Download `osert-suite-macos-arm64.dmg` for Apple Silicon, or `osert-suite-macos-x64.dmg` for an Intel Mac, open it and drag **OSERT Suite** to Applications. It carries its own Java runtime, scan engine and browser.

The app is signed ad hoc, not with an Apple Developer ID, and is not notarised by Apple. macOS therefore refuses the first start once. Open **System Settings > Privacy & Security**, click **Open Anyway** beside the note about OSERT Suite and confirm. It starts normally from then on.

On a Mac, Cmd does what Ctrl does in every shortcut, and the menus sit in the window under the system title bar. Use **Settings > User interface > Display** if you want them merged into OSERT Suite's own title bar instead.

## Windows (64-bit)

Download `osert-suite-windows-x64.zip`, unpack it anywhere and run **OSERTSuite.exe** in the **OSERTSuite** folder. Nothing is installed: the folder holds its own Java runtime, the release jar with the engine, and the browser, and it runs from wherever you unpacked it.

The program is not signed, so Windows SmartScreen asks once before the first start. Click **More info**, then **Run anyway**. It starts normally from then on.

## Common startup problems

- **The AppImage does nothing when double-clicked.** It is not executable yet. Use the file manager's Properties dialog as above, or `chmod +x osert-suite-linux-x64.appimage`.
- **macOS says the app cannot be opened.** This is expected on first launch because the app is ad hoc signed and not notarised. Use **System Settings > Privacy & Security > Open Anyway**.
- **SmartScreen blocks the Windows program.** Click **More info**, then **Run anyway**. The ZIP is not signed.
- **A blank white window on a tiling compositor.** Under sway, i3, Hyprland, river, dwl, bspwm and labwc, Java's X11 toolkit needs a hint. The AppImage and the dev launcher set `_JAVA_AWT_WM_NONREPARENTING=1` for these desktops automatically; if you launch the app another way, set that environment variable yourself before starting it.
- **Text or controls look too small or too large.** Scaling is detected and applied at startup, and can be changed under **Settings > User interface > Display**.
- **The bundled browser will not start.** Some systems, including recent Ubuntu releases, restrict unprivileged user namespaces. Tick **Settings > Tools > Browser > "Allow OSERT Suite's browser to run without a sandbox"** and restart the browser.
- **A component seems to be missing.** Release packages are complete: engine, browser, driver and runtime are all bundled, except that the Linux ARM64 AppImage uses the system's Chromium and chromedriver. If you are running a development build from source instead, fetch the pinned engine, browser and JDK with `./fetch-zap.sh`, `./fetch-browser.sh` and `./fetch-jdk.sh`. A plain development jar with no browser installed can offer an in-app browser download the first time you open one.
- **Your platform is not listed.** There are no 32-bit release builds. Run one of the supported platforms above.

## Running without a window

Start OSERT Suite with `--headless` to run it with no window, for a server or a build machine. The proxy listeners, the scan engine, the REST API and the MCP server come up as they do with a window, and an agent can do the same things through MCP or REST. Name a project file to open it, or to create it when it is not there yet; with none named the session is a temporary one.

```sh
./osert-suite-linux-x64.appimage --headless work.osertsuite                        # Linux
/Applications/OSERTSuite.app/Contents/MacOS/OSERTSuite --headless work.osertsuite  # macOS
OSERTSuite.exe --headless work.osertsuite                                         # Windows
```

- **Set it up in the app first.** A headless start uses the same settings as the windowed one: turn on the REST API under **Settings > Suite** and add an agent under **Settings > AI** once, in the window. Then start headless.
- **When it is ready** it prints one line, `osertsuite-headless-ready`, with the proxy port, the REST API port and the MCP address.
- **Nobody can answer a question.** A change an agent asks for that would be asked about in the window is refused. A reopened project's scans and live tasks wait to be resumed, as they do after the startup dialog's default.
- **Stop it with Ctrl+C or the system's stop signal.** The project is saved on the way out, as when the window is closed. Windows ends a process that is killed at once with no chance to save; the project still streams to its file as it is used.
- **On Windows the program has no console of its own.** Send its output to a file to see the ready line (`OSERTSuite.exe --headless work.osertsuite > osertsuite.log`), and end it with `taskkill /IM OSERTSuite.exe /F` or from Task Manager.
- **It does not restart itself.** The window version starts again to apply a memory limit or a display scale; a headless start never does, so a service manager keeps the process it started. Set the memory limit with `JAVA_TOOL_OPTIONS=-Xmx4g`.
- **A name that is not a project file stops the start** with an error: a project file ends in `.osertsuite`. A session that saves nowhere would lose its work with no one there to see it.
- **It is saved as it goes**, every 30 seconds when something changed, as with a window.
- **Left out because there is no window:** extensions (their tabs and menus have nowhere to go), and the prompt for credentials when a server asks for platform authentication, which is declined.

## Diagnostics

Uncaught errors are kept in `~/.osertsuite/logs/errors.log`, even when the app was started from a desktop icon with no console. For a fuller trace, start the app with the `--debug` flag: each session then writes a dated file such as `~/.osertsuite/logs/osertsuite-20261203-190612.log` and prints the same lines to the console. The log records the OSERT Suite version, Java version and operating system at startup.

If something still does not work, [open an issue](https://github.com/osert-org/osert-suite/issues) and say which version you are running (the timestamp in the title bar) and which platform and OS version you have. The macOS and Windows builds are newer than the Linux one, so reports from those platforms are especially useful. For questions about the safety of a download, see [Verify a download]({{ site.baseurl }}/docs/verify/).
