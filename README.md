# TrunkDeck

**A scanner-style trunking monitor for Windows and Linux.** TrunkDeck follows a P25 trunked radio system's control
channel, decodes the voice calls (Phase 1 and Phase 2) with its own built-in engine, plays them, records them, and can
stream them to Broadcastify, OpenMHz or your own Rdio Scanner server - all from one window, no other radio software needed.
Also EDACS, Yaesu System Fusion DN voice and analog FM (tested on real systems), and, new and **untested**: DMR, NXDN, Motorola Type II (SmartNet / SmartZone), ProVoice and Fusion VW voice.

![TrunkDeck 1.7.6 main window](docs/screenshots/monitor.png)

*TrunkDeck 1.7.6 beta with a Custom orange-on-black display, the Pure black background and the app tinted to match (Display colors on the Monitor page).*

### [⬇ Download TrunkDeck (Windows & Linux)](https://github.com/rcummings14/TrunkDeck/releases/latest) &nbsp;·&nbsp; [▶ Watch the 7-minute tour](https://www.youtube.com/watch?v=iAd6VPXa0ZE)

> **Provided as-is.** TrunkDeck is a hobby project shared in the hope that it is useful. There is **no support and no
> warranty** of any kind, and issues or pull requests **may not be answered**. See [LICENSE](LICENSE).

If TrunkDeck is useful to you, you can support it here: [https://paypal.me/TrunkDeck](https://paypal.me/TrunkDeck)

## What's new in 1.7.5

* **More kinds of radio system** (new; **untested** on real systems unless marked tested; please report how they work on
  [GitHub Issues](https://github.com/rcummings14/TrunkDeck/issues)). Choose them under **Kind** on the Systems page:
  * **DMR conventional:** channels with their colour code and timeslot (`450.0000:1/2`), or both timeslots.
  * **DMR trunked:** Tier III, Capacity Plus, Connect Plus and XPT. Enter each repeater as `number=MHz`
    (`1=451.0125, 2=451.5125`): the LPCN on Tier III, the LCN on the others; Capacity Plus LSN pairs work too
    (`1-2=451.0125`). Plain frequencies still work: repeater N is then the Nth frequency.
  * **NXDN conventional and NXDN Type-C trunked:** NXDN48 and NXDN96 are detected automatically. Sites that use channel
    numbers take `number=MHz` entries (`37=451.0125`). Changing the Kind from NXDN trunked to another kind removes
    those entries and keeps their frequencies. TrunkDeck locks onto NXDN only after two frames in a row, one of them
    with a checksum that passes, so an empty channel no longer shows "TG 0" calls made from noise.
  * **Analog FM (conventional):** channels with names and an optional CTCSS (PL) tone per channel (`155.3700:100.0 Fire`),
    plus a squelch setting from 1 to 10.
  * **Motorola Type II**, described below.
  * **EDACS / ProVoice**, described below.
  * **Yaesu System Fusion (conventional):** repeater or simplex frequencies with optional names (`147.1650 WV8HC`).
    DN and VW voice are detected automatically. Each call shows the caller's callsign, the destination and the
    DG-ID (used as the talkgroup, so DG-IDs can be named and muted on the Talkgroups page). Analog FM users on a
    mixed-mode (AMS) repeater, often heard through WIRES-X, are played as analog calls. DN voice has been tested on a real repeater; VW voice only against simulated
    signals and frames built with MMDVMHost's encoder.
  * DMR, NXDN and Fusion DN voice use the AMBE+2 codec, so they need JMBE 2.x, the same as P25 Phase 2.
  * **Set up from RadioReference** now imports these system types too, instead of refusing them.
* **Motorola Type II SmartNet / SmartZone** (new, **untested**): a new system kind on the Systems page. TrunkDeck
  decodes the 3600 bit/s Type II control channel (with error correction; damaged messages are thrown away rather than
  misread) and follows each call. The grant says whether the voice is analog FM or P25. If TrunkDeck joins a call late,
  it uses the talkgroup's last known mode. Encrypted, emergency and patch flags and the talking radio's ID are shown.
  * **Band plan** setting: *Auto* covers 800 MHz (rebanded, standard and splinter, checked against the channel number the
    site announces) and 900 MHz. VHF / UHF systems need their base frequency, spacing and offset typed in
    (for example `136.0000, 12.5, 380`), with several rows separated by `;` when the system has more than one
    (Unitrunker's *custom band plan*).
  * Tested only against simulated signals, since there was no Type II system nearby to try it on. If you have one,
    please report how it works on [GitHub Issues](https://github.com/rcummings14/TrunkDeck/issues).
  * Protocol facts came from gr-smartnet and trunk-recorder; no code was copied (see [NOTICE.txt](NOTICE.txt)).
* **EDACS and ProVoice** (new; EDACS **tested on a real system**, ProVoice voice not yet): a new system kind on the Systems page. TrunkDeck decodes the 9600 bit/s
  EDACS control channel (standard, networked, extended addressing, with or without ESK) and follows each call, on analog
  FM or ProVoice digital voice as the grant says. ProVoice is played with the same IMBE codec (JMBE) as P25.
  * Grants name a logical channel number, so the site's channels are listed as `LCN=MHz`
    (for example `851.0125, 1=851.0125, 2=851.2625`). Set up from RadioReference fills them in.
  * EDACS has been tested on a real system. ProVoice voice has only been tested against simulated signals; if you
    have a ProVoice site, please report how it works on [GitHub Issues](https://github.com/rcummings14/TrunkDeck/issues).
  * The EDACS message decoding comes from DSD-FME (ISC licence); the receiver, error correction and ProVoice
    decoder are TrunkDeck's own, written from protocol facts in DSD-FME, DSD and mbelib (see [NOTICE.txt](NOTICE.txt)).
* **RadioReference import:** SmartNet, SmartZone and Type IIi systems now import as Motorola Type II (before, they
  imported as P25). Type I still imports as P25. **Note:** some RadioReference listings still say "Type II SmartZone"
  for systems that have since moved to a P25 control channel. If the Engine page shows P25 (NAC, WACN, system ID) on
  your control channel but no calls, change the system's Kind to *Trunked (control channel)*.
* **Hold / Scan / Down / Up / Lockout for analog and P25 conventional** (Monitor page): while an analog FM or P25
  conventional system is running, these buttons appear under the scanner display. They only show for those systems.
  * **Hold** stays on the channel you are hearing (or the last one heard): only that channel plays, and a receiver that
    steps through channel groups stops stepping.
  * **Down** / **Up** step through the channels in the order you entered them, wrapping around, and hold each one.
  * **Scan delay** (Systems page): how many seconds scanning waits on a channel after a transmission ends, so you hear
    the reply. 0 to 30, default 2.
  * **Scan speed** (Systems page): seconds on each group of channels when they don't all fit in the receivers'
    windows. 1 to 10, default 1.5 (was 5).
  * **Scan** goes back to all channels.
  * **Lockout** skips the channel you are hearing (not played, recorded or scanned), saved with the system.
    **Locked out (n)** unlocks them.
  * The display shows *HOLDING*, the channel name and its frequency. Other channels the receivers already cover are
    still recorded while you hold.
* **Call log for Excel:** **Export CSV…** under the live call log saves the selected rows (or all of them), and
  **Save daily history** (optional, off by default) writes every call to a CSV file per day in the recordings folder's
  `call-history` folder. Each call has its date, time, talkgroup, radio, frequency, length and signal level.
* **Column order and widths** of Active calls and the live call log are remembered after a restart. Right-click a
  column header → **Reset columns**.
* **Paste a frequency table** into the Channels box of a conventional system (analog FM, P25, DMR or NXDN): rows
  copied from a RadioReference frequency page (with or without the header row), a CHIRP CSV, or spreadsheet columns. Paste with Ctrl+V or right-click → Paste.
  The rows of that system's mode are added with their names and tones (CTCSS for analog, NAC for P25, colour code for
  DMR). Other modes and channels already listed are left out, and a message says how many were added. Paste several
  tables to build one system. Nothing is downloaded: TrunkDeck only reads what you copied.
* **PPM calibration with a waterfall** (Engine page → **Calibrate…** next to each RTL-SDR, and each SDRplay / HackRF /
  LimeSDR / USRP receiver, untested with HackRF, LimeSDR and USRP): a live waterfall around a
  control channel or a NOAA weather station, with a line where the signal should be. Turn PPM until the signal sits on
  the line, or press Auto, then Save & close. Monitoring pauses while it's open and starts again when it closes.
* **Easier tone entry for analog channels:** `154.8225 206.5` and `154.8225: 206.5` are now read the same as
  `154.8225:206.5` (frequency, then its CTCSS tone).
* **P25 explicit-channel sites** (December 18, 2026). On P25 sites that use explicit channels, where the radios
  transmit on a separate uplink channel (common on VHF), the uplink channel number showed up as a talkgroup, for
  example TG 717, 846, or 891 on the band's base frequency (138.00000 MHz), next to every real call. TrunkDeck also
  tried to tune those calls, which could keep the tuner from real ones. The multi-block grant was read two bytes
  early. Those calls are gone and the real calls are unchanged. A unit-to-unit call announced the same way now shows
  the right radios and channel. Reported on the Saskatchewan PPSTN.
* **DMR Tier III channel numbers** (December 18, 2026). On DMR Tier III sites whose grants name a voice channel
  only by its number, a channel missing from the channel list got a frequency guess that was usually wrong, so
  calls showed their talkgroups but had no audio. TrunkDeck now works the missing channel out from the channels
  that are listed: when two or more of them follow one numbering (a base frequency plus the channel number times
  12.5, 6.25 or 25 kHz), the missing channel follows it too. A channel you list yourself still comes first, and
  the engine log says when a channel was worked out this way. Big thanks to enforcer52, who tracked this down on
  a live Tier III system, and whose testing and detailed reports have been behind much of TrunkDeck's DMR work.
* **New system folder name** (December 18, 2026). When you made a system with New system and saved it under its own
  name, its folder in the systems folder kept the name New_system. The folder now takes the system's name when the
  system is first saved (with _2, _3 and so on if that name is already used), and the last-used and auto-start
  settings follow it. Folders of existing systems keep their names. Reported by enforcer52.
* **Queued calls on the display** (December 20, 2026). With the speaker in Queue mode, the display now names only the
  call you are hearing. Before, a DMR, NXDN, Fusion or analog call that was still waiting its turn took over the
  display at once, so the name of the last queued call showed while the first was still talking. The name now changes
  when the next call is heard, in the full window, in Display only and on the home-network page. Reported by
  enforcer52.
* **Label bar in Display only** (December 20, 2026). With the Full color display, or your own label bar colour, the
  bar was drawn across the top of the buttons. It now sits behind the field labels.

## Features

* **Native P25 engine** (written in Java from the TIA-102 standards): Phase 1 control channel (C4FM, and LSM/CQPSK for
  simulcast with automatic selection), Phase 2 TDMA control channels (as some Harris sites use), Phase 1 (IMBE) and
  Phase 2 TDMA (AMBE+2, both slots) voice, encryption and
  emergency flags, priority, talkgroup mute / lockout, radio-ID names (DSD+ `.radios` or CSV import).
* **P25 conventional** (tested on a real system): save a system of fixed channels (from RadioReference when it lists them, or by typing the
  name and the frequencies yourself, with an optional NAC). Press Start the same way as a trunked system. TrunkDeck
  listens on those channels and decodes the P25 voice. Encrypted calls are skipped.
* **Receivers:** one **Airspy R2** (about 8.8 MHz at 10 MS/s - often a whole site at once, many calls decoded in parallel)
  and/or one or more **RTL-SDR** dongles (a control dongle plus roaming voice dongles). Own drivers - no SDR# / SDRTrunk.
  Also **SDRplay** (tested), and **HackRF One**, **LimeSDR** and **Ettus USRP** (**untested**), through SoapySDR - see
  [Supported receivers](#supported-receivers).
* **Other radio systems** (new in 1.7.5; EDACS, Fusion DN voice and analog FM tested on real systems, the others **untested**): DMR (conventional, Tier III, Capacity Plus, Connect Plus, XPT),
  NXDN (conventional and Type-C trunking), Motorola Type II SmartNet / SmartZone (analog or P25 voice), Yaesu System
  Fusion, and analog FM channels with CTCSS, including Hold / Scan / Up / Down on the Monitor page. See [What's new](#whats-new-in-175).
* **DMR and NXDN decoders** are Dennis Sheirer's [SDRTrunk](https://github.com/DSheirer/sdrtrunk) code (GPL-3.0-or-later), included as source under `src/io/github/dsheirer`, with the DSP and error-correction classes those decoders use. Digital voice is played by his [JMBE](https://github.com/DSheirer/jmbe) codec (P25 Phase 1 and Phase 2, DMR, NXDN, Fusion DN, and ProVoice), compiled on your computer. See [Contributors & credits](#contributors--credits).
* **Big scanner display** with colour themes (Full color, SDS-style, amber, ... or your own colours, including the bars
  and the display border), glow, scan lines, backlight on calls, SCANNING ticker.
* **Control-channel signal meter** (1.7.2): the scanner display shows a signal meter on the control-channel row so you
  can compare sites and antennas.
* **Display only** mode: the window shrinks to just the scanner display (resizable, draggable, always-on-top option);
  double-click to get the full window back. Everything keeps running.
* **Home network page:** from another computer on the same home network, a password-protected page that looks like the
  Monitor (scanner display, signal meter, active calls, talkgroups). Listen, start and stop, mute, and hold. Turn it
  on from Setup & Help → Home network. For the home network only.
* **System tray:** close or minimize to the tray (or to Display only) - your choice.
* **Streaming / uploads** (optional): **Broadcastify Calls**, **Broadcastify Feeds** / any Icecast server (MP3),
  **OpenMHz**, **Rdio Scanner**. Live talkgroup assignment, status and retry on the Streams page.
* **Set up from RadioReference** (1.6.0): sign in with your own RadioReference Premium account, pick state → county →
  system, the site(s) and talkgroups (encrypted ones marked and unticked), and TrunkDeck creates the system with its
  control channels and talkgroup names. *Refresh* later merges new and renamed talkgroups and keeps your own settings.
  Needs a RadioReference app key (not in this repository - see [below](#radioreference-app-key)).
* **Shared talkgroup lists** (1.7.2): sites of the same radio system share one talkgroup list (matching WACN and
  System ID, or imported from the same RadioReference system). Names, favorites, mutes, record, priority, and stream
  assignments stay in sync. Radio ID names stay per site.
* **Now-playing tags** on Broadcastify Feeds / Icecast (1.5.1): the talkgroup (optionally the radio) of the call playing
  is sent as the stream title, in step with the audio - your choice of format, an optional text between calls, and a
  *Send test tag* button. A separate short request: the audio connection is never touched.
* Recordings of every call, played back in the app (a live call pauses playback), call log, Active-calls table, control-channel decode meter, activity graph, per-call
  diagnostics, talkgroup CSV import (RadioReference format), Simple and Advanced views.

| Display only | Streams | Colours |
|---|---|---|
| ![Display only](docs/screenshots/display-only.png) | ![Streams page](docs/screenshots/streams.png) | ![Display colours](docs/screenshots/colors.png) |

More: [Now-playing tags](docs/screenshots/now-playing-tags.png) · [Simple view](docs/screenshots/simple-view.png) · [Display only right-click menu](docs/screenshots/display-only-menu.png) · [Systems page](docs/screenshots/systems.png) · [Talkgroups page](docs/screenshots/talkgroups.png) · [Engine page](docs/screenshots/engine.png)

*All screenshots show a simulated signal and a fictional example system (made-up names, frequencies and IDs).*

## Install

Download the file for your system from the [Releases](../../releases) page.

### Windows 10/11 (64-bit)

1. Unzip **`TrunkDeck-1.7.5-windows.zip`**, open `TrunkDeck\windows` and double-click **`Install.bat`**
   (SmartScreen: *More info → Run anyway*). It downloads the Eclipse Temurin Java runtime into TrunkDeck's own folder
   (checksum-verified) and adds Start Menu and Desktop shortcuts. Installs for your user only, no admin rights needed.
2. **USB driver (once per receiver):** run [Zadig](https://zadig.akeo.ie), *Options → List All Devices*, pick the
   RTL-SDR (*Bulk-In, Interface (Interface 0)*, USB ID `0BDA 2838`) or the Airspy (`1D50 60A1`), choose **WinUSB**,
   *Replace Driver*, then replug the receiver.
3. Start **TrunkDeck** from the Start Menu.

Uninstall: *Settings → Apps → TrunkDeck*.

### Linux (Fedora, Ubuntu, Debian, Mint, Arch, Raspberry Pi OS 64-bit)

```bash
tar xzf TrunkDeck-1.7.5-linux.tar.gz
cd TrunkDeck/linux
./install.sh
```

The installer downloads the Java runtime (checksum-verified), adds an app-menu entry, a desktop shortcut and a
`trunkdeck` command, and offers to set up USB access (a udev rule for RTL-SDR and Airspy, and blocking the DVB-T driver
that grabs RTL-SDR dongles). Replug the receivers afterwards. The Airspy needs `libusb1` (`sudo dnf install libusb1`,
Debian/Ubuntu: `libusb-1.0-0`). GNOME needs the *AppIndicator* extension for the tray icon.

Uninstall: `~/.local/share/trunkdeck/uninstall.sh`.

### Supported receivers

| Receiver | Status | What you install besides TrunkDeck |
|---|---|---|
| **RTL-SDR** (RTL2832U) | Tested | Windows: WinUSB driver via Zadig. Linux: the installer's USB setup. (librtlsdr is bundled.) |
| **Airspy R2** | Tested | Windows: WinUSB driver via Zadig. Linux: USB setup + `libusb1`. (TrunkDeck's own driver.) |
| **SDRplay** RSP1A / RSP1B / RSP2 / RSPdx / RSPduo | Tested (RSP1B) | The **SDRplay API 3.15+** from [sdrplay.com](https://www.sdrplay.com) (not redistributable) + SoapySDR; the Windows release includes the updated SDRplay module |
| **HackRF One** | **UNTESTED** (1.7.0) | SoapySDR + HackRF module (Windows: also WinUSB via Zadig) |
| **LimeSDR** (USB / Mini) | **UNTESTED** (1.7.0) | SoapySDR + LimeSuite module |
| **Ettus USRP** (B2xx, N2xx, X3xx...) | **UNTESTED** (1.7.0) | SoapySDR + UHD module, then `uhd_images_downloader` once |

**UNTESTED** = new in 1.7.0 and not yet tried with real hardware (only with simulated receivers in `test/p25monitor/SoapyTests.java`).
The Engine page marks those receivers *(untested)* ([screenshot](docs/screenshots/engine-untested-receivers.png)). If one doesn't work, please open an
[issue](https://github.com/rcummings14/TrunkDeck/issues) with *Copy diagnostics* from the Engine page, the receiver model,
your OS and driver versions.

SoapySDR in short (details: *Supported receivers* in [stage/README.md](stage/README.md)) - none of it is bundled:
* **Windows:** [PothosSDR](https://downloads.myriadrf.org/builds/PothosSDR/) (`PothosSDR-2021.07.25-vc16-x64.exe`)
  supplies SoapySDR and the HackRF, LimeSDR and USRP modules. TrunkDeck ships an updated SoapySDRPlay3 module and loads it ahead of PothosSDR's older copy. SDRplay also needs API 3.15+ from SDRplay.
* **Debian/Ubuntu:** `sudo apt install libsoapysdr0.8 soapysdr-module-hackrf soapysdr-module-lms7 soapysdr-module-uhd`
* **Fedora:** `sudo dnf install SoapySDR soapy-uhd uhd` (HackRF / LimeSDR modules: radioconda or build from source).
* **SDRplay on Linux:** SDRplay API 3.15+, then build [SoapySDRPlay3](https://github.com/pothosware/SoapySDRPlay3). Windows includes the updated module.

### First start

1. **Systems** page: **Set up from RadioReference** (needs a RadioReference Premium account and a build with an app key),
   or add your system by hand - its control channel(s) in MHz (RadioReference lists them; use the ones marked
   *c*). Pick the **Kind** first: P25 trunked (the default), P25 conventional, DMR, NXDN, Motorola Type II, EDACS, Yaesu System Fusion or analog FM. The preloaded *Example County* presets are **fictional** placeholders; delete them if you like.
2. **Talkgroups** page: import your talkgroup CSV (RadioReference export works as-is; `talkgroups_template.csv` is a template).
3. **Engine** page → *Voice codec*: click **Build from source…** once to build Dennis Sheirer's JMBE voice codec on your PC (see the
   legal note below). Without it, calls are followed but silent.
4. Plug in the receiver(s) and press **START MONITORING**.

The full manual (every page, streaming setup, Airspy notes, troubleshooting) is [stage/README.md](stage/README.md); it is
also included in the download.

## Build from source

You need a **JDK 22 or newer** (`javac` and `jar` on the PATH) and `bash` (on Windows: Git Bash or WSL).

```bash
bash build.sh            # compiles src/ into build/trunkdeck.jar
bash build.sh test       # ... and runs the automated tests (some are skipped without test recordings / a display)
bash assemble_pkg.sh     # assembles pkg/TrunkDeck (app, installers, licences, source)
python3 make_zip.py      # writes dist/TrunkDeck-<version>-windows.zip, -linux.tar.gz and SHA256SUMS.txt
```

### RadioReference app key

RadioReference's web service needs an **app key**, issued to the app's developer. It is **not** in this repository and
must never be committed (`rr-app-key.txt` is in `.gitignore`). Without one, everything works except *Set up from
RadioReference*, which then says it isn't available in this build. TrunkDeck looks for the key in this order:

1. the environment variable `TRUNKDECK_RR_APP_KEY`;
2. a file `rr-app-key.txt` (just the key) next to the app, or in the settings folder (*Engine → RadioReference app key*
   writes it there);
3. a key built into the packaged app: `RR_APP_KEY=your-key bash build.sh` writes it (obscured) into `build/trunkdeck.jar`
   only - never into `src/`. Anyone can extract a key from a binary, so only do this for builds you distribute
   under RadioReference's terms for that key.

Each user signs in with their **own** RadioReference Premium account; RadioReference data is for personal use and must
not be mirrored or republished. TrunkDeck only contacts RadioReference while the wizard is open. Tests use a mock
server (`test/p25monitor/rr/MockRr.java`, fictional data); no key is needed to build or test.

Run without installing (Linux, with a system Java 22+): `bash pkg/TrunkDeck/linux/run.sh` after `assemble_pkg.sh`.
The bundled native libraries (`stage/native`) are prebuilt `librtlsdr` and `libusb`;
their source archives are in `stage/third-party`.

Optional test inputs (never committed, see `.gitignore`): public P25 sample recordings in `samples/`, your own
recordings via `-Dtrunkdeck.testdata=DIR`, your own DSD+ file via `-DradiosFile=FILE`, a JMBE jar via `-Djmbe=FILE`.
Tests that need them are skipped when they are missing.

## Legal

* **Only monitor and stream unencrypted traffic, and follow your local laws.** Receiving public-safety radio is legal in
  much of the US, but some states and countries restrict scanners (for example in vehicles) or the use or rebroadcast of
  what you hear. You are responsible for how you use this software. TrunkDeck does not decrypt encrypted calls.
* **Voice codec / patents:** TrunkDeck does **not** include a voice codec. On request it downloads the source of
  [JMBE](https://github.com/DSheirer/jmbe) by Dennis Sheirer (GPL-3.0) and compiles it on your computer, or uses a JMBE jar you choose.
  His codec plays P25 Phase 1, P25 Phase 2, DMR, NXDN, Fusion DN, and ProVoice.
  The IMBE and AMBE+2 vocoders it implements are subject to patents held by Digital Voice Systems, Inc.; check whether
  you need a licence where you live.
* Broadcastify, OpenMHz, Rdio Scanner, RadioReference, Airspy, RTL-SDR, SDRplay, HackRF, LimeSDR, Ettus and USRP are names of their respective owners;
  TrunkDeck is not affiliated with or endorsed by any of them.

## Contributors & credits

Built by Ray Cummings.

**SDRTrunk**

* **Dennis Sheirer** wrote the SDRTrunk and JMBE code TrunkDeck uses. [SDRTrunk](https://github.com/DSheirer/sdrtrunk) (GPL-3.0-or-later): the DMR and NXDN decoders, and the DSP, error-correction, and shared message classes they use, are his code, included as source under `src/io/github/dsheirer`. Each file keeps his copyright and licence header. See [NOTICE.txt](NOTICE.txt) and [src/io/github/dsheirer/README-TRUNKDECK.txt](src/io/github/dsheirer/README-TRUNKDECK.txt). The P25 AMBTC site-status field positions in `src/p25monitor/p25/Pdu.java` follow his classes. That file is TrunkDeck's own code. [JMBE](https://github.com/DSheirer/jmbe) (GPL-3.0), his voice codec, plays P25 Phase 1, P25 Phase 2, DMR, NXDN, Fusion DN, and ProVoice, and is compiled on your computer.

**Contributors**

* **lwvmobile** ([@lwvmobile](https://github.com/lwvmobile)), author of [DSD-FME](https://github.com/lwvmobile/dsd-fme):
  helped with the EDACS control-channel messages (TrunkDeck uses DSD-FME's EDACS message decoding; see
  [NOTICE.txt](NOTICE.txt)), sent real ProVoice frames to check the ProVoice decoder against, and sent the recording
  of a Phase 2 TDMA control channel that TrunkDeck's TDMA control-channel support was built and checked on.
* **Ed** tested EDACS on a real system and sent the recordings the EDACS fixes were found with.
* **Tim** ([@Timjnev](https://github.com/Timjnev)): DMR and P25 conventional testing, bug reports and ideas. The analog
  Hold / Scan buttons, the profiles in the 1.7.6 beta (more than one window, each with its own setup), and playing back
  the last 50 calls without recording them were Tim's ideas. Tim also reported that analog FM calls could not be
  replayed, which is now fixed.
* **Enforcer52** ([@Enforcer52](https://github.com/Enforcer52)): DMR testing on real systems, with the detailed reports and
  engine diagnostics behind many of the DMR fixes, including two Tier III problems where calls showed but had no audio.
  The voice level meter on the display was Enforcer52's idea. Enforcer52 also reported that the display named a queued
  call while another was still being heard, which is now fixed.
* **phillydjdan** ([@phillydjdan](https://github.com/phillydjdan)): the Display-Only idea
  ([Discussion #15](https://github.com/rcummings14/TrunkDeck/discussions/15)) and DMR testing.
* **kd8bxp** ([@kd8bxp](https://github.com/kd8bxp)): SDRplay testing, the auto-start idea and the Linux line-ending catch.

## License

Copyright (C) 2026 Ray Cummings. TrunkDeck is free software licensed under the GNU General Public License v3.0 or later. See [LICENSE](LICENSE). Versions 1.7.4.1 and earlier were released under the MIT License.
Bundled third-party components keep their own licences (FlatLaf, librtlsdr, libusb, java-lame, JTransforms, ...);
SoapySDR, most SoapySDR modules and the SDRplay API are not bundled (you install them yourself). The Windows release includes the MIT-licensed SDRplay module; the proprietary SDRplay API still comes from SDRplay:
see [NOTICE.txt](NOTICE.txt) and [stage/licenses/THIRD-PARTY.txt](stage/licenses/THIRD-PARTY.txt).
