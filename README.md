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

## What's new in 1.7.6 beta

### Upgrading from 1.7.5

1. Close TrunkDeck.
2. Make a backup (recommended). Type `%APPDATA%` into the File Explorer address bar, then copy the `TrunkDeck` folder you see there to somewhere safe. It holds your systems, talkgroups and settings. On Linux, copy `~/.trunkdeck`.
3. **Do not uninstall 1.7.5.** Unzip the 1.7.6 download, open its `windows` folder and double-click **Install.bat**. It replaces 1.7.5 and keeps your systems. On Linux, run `./install.sh` in the `linux` folder instead.
4. Start TrunkDeck. The window title says **TrunkDeck — Main**, and your systems are in the **SYSTEM** box at the top. Pick one and press **START MONITORING**.
5. No **Engine** page in the page list? Click **Advanced** next to the TrunkDeck name at the top. The Simple view hides the Engine page.

**If your systems are not there**

* **The title is not TrunkDeck — Main, or the SYSTEM box shows Example County.** This window opened a different profile. Close it, open TrunkDeck again and choose **Main**.
* **Do not click New profile to get your systems back.** A new profile starts empty, with only the Example County demo.
* **The title is TrunkDeck — Main but the SYSTEM box is empty.** Close TrunkDeck and open `%APPDATA%\TrunkDeck\systems` (Linux: `~/.trunkdeck/systems`). Each system is a folder with a `system.properties` file in it. If the folder is empty, copy your system folders back from your backup, then start TrunkDeck. If the folders are there and the box is still empty, please report it on [GitHub Issues](https://github.com/rcummings14/TrunkDeck/issues).
* **You uninstalled 1.7.5 and said Yes to deleting your systems.** Close TrunkDeck and copy your backed-up `TrunkDeck` folder back to `%APPDATA%` (Linux: copy `.trunkdeck` back to your home folder).

### What profiles are

**Profiles** are what is new in this beta. A profile is one complete setup: its own systems, settings and dongles. Your existing setup is now the profile called **Main**. You can open more than one TrunkDeck window at a time, each with its own profile and its own dongle. For example, one window can listen to one system while another listens to a second system. Thanks to Tim for the idea. This is a beta. TrunkDeck 1.7.5 stays the regular release.

A short video shows the first open, how to open systems already on this computer, and how to run more than one window: [TrunkDeck-how-profiles.mp4](https://github.com/rcummings14/TrunkDeck/releases/download/v1.7.6-beta/TrunkDeck-how-profiles.mp4) on the [1.7.6 beta release](https://github.com/rcummings14/TrunkDeck/releases/tag/v1.7.6-beta).

One profile, when no other window has it open, opens on its own. Open TrunkDeck again, or open it when more
than one profile is saved, and **Open a profile** asks which one this window should use. Each row shows the
profile name and the dongles it uses, or "already open in another window". **Open** works only for a profile
that is free. Double-click a free row to open it. A profile already open in one window cannot be opened in another.

**New profile** asks for a name, then **Dongles for this profile**. TrunkDeck looks for the dongles that are
plugged in. The free ones start checked, as Auto. Uncheck a dongle to leave it Off. START leaves an Off
dongle closed, so another window can use it. A dongle another window already has open is a note, naming that
window, and it stays there until that window is stopped. You can set it on the Engine page after. If nothing
is plugged in, the profile is still saved. Choose the dongles on the Engine page once a stick is plugged in.

The window title is the profile name. At the top, **PROFILE** shows that name. Click it for **Rename this
profile**, **Save a copy for another window**, or **Delete this profile**. Setup & Help has the same
buttons. A copy asks for a name, then the same dongle list. A checked dongle keeps the role it already
had. An unchecked dongle is Off. TrunkDeck says the copy was saved. Open TrunkDeck again and pick it.

**Delete** removes a saved copy. On **Open a profile**, select the copy and press **Delete**. TrunkDeck
asks first. That copy's systems and settings are removed. Recordings are kept. The Main profile stays.
A profile already open in another window stays until that window is closed. Deleting the copy this
window has open closes this window. The other windows stay open.

Each window still listens to one system. To hear a second system at the same time, save a copy, open that
copy in another window, select the other system there, and give that window its own dongle. You can change
dongles later on the Engine page. A role, PPM, or bias-T change is saved and takes effect after you press
STOP, then START. Gain still applies while you are monitoring.

A tuner another window has open (monitoring, Find systems near me, or PPM calibration) is hidden from this
window's tuner list, from Find systems near me, and from the dongle chooser, and this window will not open
it. It comes back when that window is stopped. This window still shows the tuners it is using. A stopped
window does not hide its dongles. In use means the dongle is actually open.

Also in this beta:

* **Control channel recovery.** A P25 control channel that is still heard but gives no messages now comes back by itself. TrunkDeck could sit on SYNC - NO CONTROL DATA until STOP and START when Demodulator was set to C4FM or LSM. Its decoder is now started again after 6 seconds, and if that does not help, the RTL-SDR's USB stream is restarted after 30 seconds (not while a call is on it, and at most every 10 minutes). On a site with two control channels in the list, the one the site is not using was taken for a fault, and the control dongle was restarted several times for it. It is now left alone while the other one is received. Copy diagnostics shows the Demodulator setting and how long ago the last control message came. It also hides the serial number of an SDRplay, HackRF or LimeSDR, as it did for RTL-SDR dongles.
* **Weak P25 signals.** A P25 voice call that is weak, fading, or distorted by an echo or a second transmitter now loses less audio. Damaged voice is repaired from how clearly each part of it was received, and a fade over the start of a voice block no longer costs the whole block. Tested with made-up signals only.
* **P25 calls that stay silent.** A weak signal beside a P25 channel could pull the receiver's tuning off it between calls. A strong call that began then could stay silent from start to end, with bit errors around 10 %. TrunkDeck now notices that during the call and corrects it, and between calls the tuning goes back to where the last call was. On a conventional system, a signal that belongs to another channel in your list is left to that channel. Tested with made-up signals only.
* **Recording a conventional channel.** On a conventional system, **Record voice-channel I/Q** on the Engine page now saves the next 5 transmissions on your channels, up to 30 seconds each. Each file starts 3 seconds before the signal, and a signal that does not decode is saved too. Before, it worked on trunked P25 calls only. If calls break up on a conventional channel, one or two of these files help find out why.
* **NXDN trunking.** A call on a frequency the control receiver can't reach now goes to a second receiver, when one is free. The search for a control channel waits for a call that is being heard instead of cutting it off. A voice channel that is also listed as a control channel is no longer decoded twice. Engine diagnostics counts NXDN calls, missed calls and control messages that failed their check. When the listed channels don't all fit in one receiver's window, a free second receiver now listens to the rest. The control receiver still takes its own turn on every channel, in case the second one has the worse antenna. If only the second one hears the control channel, it stays there, and the engine log says so. With one receiver, the search covers as many of them as fit at each stop and gives every channel its share of the time. Noise on a weak NXDN channel is no longer taken for a signal, which gave NO SYNC and restarted the receiver again and again. A call that begins on a listed channel that has been quiet for a while no longer restarts the control receiver. A call that is assigned but gives no voice is now one entry in the call log instead of many, and Engine diagnostics counts it as a missed call, "no NXDN voice decoded". Tested with made-up signals only, not yet on a real NXDN system.
* **Every radio on a call.** A call where several radios talk now lists every one of them in the Radio column of the live call log, the last to talk at the end, for example 3120, 3144, 3001. Before, each radio replaced the one before it, so only the last was left. Point at a long list to see all of it. Export CSV and Save daily history write the same list. On analog Motorola Type II calls, radios that reply on the same channel are now read too.
* **Live call log.** A muted talkgroup and a locked-out frequency are left out of the live call log. The
  speaker, recordings, and uploads are unchanged. Daily history still records those calls when Save daily
  history is on. Encrypted, unlisted, and other calls stay in the log.
* **Frequency and talkgroup hits.** While monitoring, the left side shows how many times each frequency and
  each talkgroup was heard this session. The page choice is a dropdown above those lists, and the lists line
  up with the top of Active calls. Counts clear the next time START is pressed. **Save logs**, under the
  lists, is off until you check it. Checking it creates Monday through Sunday folders next to `trunkdeck.log`
  in this profile's logs folder and writes one CSV pair for the session, named from the time monitoring
  started. A session that runs past midnight stays in the start day's folder. Stopping leaves the last counts
  on screen. The files are not loaded back into the lists. Turning Save logs off does not delete the folders.
  On a P25 conventional channel, a transmission picked up before its talkgroup came through was counted
  as **TG 0**; it is now counted under its real talkgroup. Only one that never sends its talkgroup stays TG 0.
* **Show talkgroups on DMR and NXDN.** The Show talkgroups checkbox on the Systems page, which P25 conventional
  systems already had, is now on DMR and NXDN conventional systems too. Turn it off to name each group call from
  the text after the frequency. A private call still shows the radio being called.
* **Bit error rate on the Engine page.** Voice call diagnostics lists each frequency's hit count and bit
  error rate for this session, and an occasional Frequencies line is written in the engine log. That percent
  is not Bit errors/frame, and it is not in the hit CSVs.
* **Bit errors/frame.** This is the average corrected bits per voice frame. It is now a column on the live
  call log. Active calls no longer shows it. The screen shows a dash when there were no voice frames. Export
  CSV and Save daily history write the number after the signal level, or leave it blank when none were
  measured. A daily file from before this build gets a blank cell inserted before Details the next time a
  call is saved.
* **Display only volume.** Roll the mouse wheel over the Display only window to raise or lower this PC's
  speaker, 5% a notch. The percent shows on the display for a moment. Mute stays as it is. Uploads, feeds,
  and recordings stay at full level.
* **Call light.** The blue light stays on while the voice is still coming out of the speakers, then goes out
  about a quarter second after it stops. Some Windows playback devices report a buffer of minutes. TrunkDeck
  ignores any report longer than the quarter second it asked for. Sound still plays through the Windows
  default device.
  Two cases could keep it on until a restart: in **Mix** or **Queue**, audio that reached the speaker
  just after its call ended; in **Priority** or **Hold**, a call that ended at the moment its last bit of
  audio was on its way to the speaker (seen after a night of monitoring). Both are fixed. As a safety net,
  the light now goes dark when no call audio has played for one second, even if TrunkDeck still counts a
  call as playing. Hang time still shows.
* **Backlight strength.** A **Backlight** slider under Backlight on calls sets how strongly a call lights
  the display, from 10% to 100%. Lower keeps the glass closer to its scanning colour. The LAN page follows it.
* **P25 explicit-channel sites.** On P25 sites that use explicit channels, where the radios transmit on a
  separate uplink channel (common on VHF), the uplink channel number showed up as a talkgroup, for example TG
  717, 846, or 891 on the band's base frequency (138.00000 MHz), next to every real call. TrunkDeck also tried
  to tune those calls, which could keep the tuner from real ones. The multi-block grant was read two bytes
  early. Those calls are gone and the real calls are unchanged. A unit-to-unit call announced the same way now
  shows the right radios and channel. Reported on the Saskatchewan PPSTN.
* **Systems page.** On the Systems page, saving a new system, or a system you are not monitoring, no longer
  switches the form back to the system being monitored. The system you saved stays on screen.
* **DMR trunking with one receiver** (December 22, 2026). With a control channel and numbered channels in the list,
  for example `454.3125, 321=454.0125, 345=454.3125, 369=454.6125`, TrunkDeck listened only on the control channel, so
  calls on the other channels showed in the log with no audio. It now listens on every numbered channel its receiver
  can cover at once. When a call is on a channel no receiver can listen to, the engine log says so. Found with a
  report and engine diagnostics from enforcer52.
* **DMR Tier III channel numbers.** On DMR Tier III sites whose grants name a voice channel only by its number, a
  channel missing from the channel list got a frequency guess that was usually wrong, so calls showed their
  talkgroups but had no audio. TrunkDeck now works the missing channel out from the channels that are listed:
  when two or more of them follow one numbering (a base frequency plus the channel number times 12.5, 6.25 or 25
  kHz), the missing channel follows it too. A channel you list yourself still comes first, and the engine log
  says when a channel was worked out this way. Big thanks to enforcer52, who tracked this down on a live Tier III
  system, and whose testing and detailed reports have been behind much of TrunkDeck's DMR work.
* **New system folder name.** When you made a system with New system and saved it under its own name, its folder in
  the systems folder kept the name New_system. The folder now takes the system's name when the system is first saved
  (with _2, _3 and so on if that name is already used), and the last-used and auto-start settings follow it. Folders
  of existing systems keep their names. Reported by enforcer52.
* **Queued calls on the display.** With the speaker in Queue mode, the display now names only the call you are
  hearing. Before, a DMR, NXDN, Fusion or analog call that was still waiting its turn took over the display at once,
  so the name of the last queued call showed while the first was still talking. The name now changes when the next
  call is heard, in the full window, in Display only and on the home-network page. Reported by enforcer52.
* **Label bar in Display only.** With the Full color display, or your own label bar colour, the bar was drawn across
  the top of the buttons. It now sits behind the field labels.
* **Find systems near me.** On the Systems page, TrunkDeck steps one RTL-SDR across the public-safety bands,
  finds the control channels that stay on, and names each one (P25, Phase 2, DMR, NXDN, EDACS, Motorola Type II,
  or Yaesu Fusion). With a saved RadioReference account it looks them up. Monitoring pauses while it searches.
  **Add selected system** is available when there is a RadioReference match, or when the signal is P25, Phase 2,
  or Motorola Type II. Those three can be set up from the control channel alone, and talkgroups are learned as
  they are heard. DMR, NXDN, EDACS, and Yaesu Fusion are named when heard, and cannot be added from a frequency alone.
* **Colored signal meter.** The control-channel meter turns green when the signal is good, yellow when it is
  weak, and red when the gain is too high, the receiver is overloaded, or the dongle is off frequency. Unlit bars are white, so those colors stand out. Point at
  the meter to see why, including how far off frequency it is. A meter with no reading stays amber. The
  home-network page uses the same colors.
* **Page background.** On the Monitor page, **Background** sets the color behind every page, card, and table.
  The choices are Midnight blue (standard), Pure black, Charcoal grey, Navy, Forest green, Dark red, Plum, and
  Custom colour. A custom colour is kept dark enough to read. The choice is saved with this profile.
* **Lines.** On the Monitor page, **Lines** sets the thin lines around each card and table. Match background
  follows the page colour. White, or Custom colour, stays when you change the background. A colour you pick
  for the lines is not darkened. In Advanced view the Control channel and Activity boxes fill with the page
  colour and use the same line around the edge. The green, yellow, and red signal bars are not these lines.
* **Live RTL-SDR gain.** Gain on the Engine page applies at once while you are monitoring, and again each
  time TrunkDeck tunes, so it does not fall back to automatic. PPM, the role (auto, control, voice, or off),
  and bias-T are saved and take effect after you press STOP, then START. Bias-T powers an LNA through the
  antenna jack (RTL-SDR Blog v3 or v4 only).
* **Font size.** The live call log has a Font setting from 9 to 24. The alpha tag stays one point larger.
  The active calls list has its own Font setting, the same range, and the alias stays one point larger.
  12 is the size TrunkDeck has always used.
* **Motorola Type II voice mode.** The grant says whether the voice is analog FM or P25. When an update does
  not say, TrunkDeck uses that talkgroup's last known mode, or else the mode most grants on this system have
  had. When none of those say, both P25 and analog FM are tried until one is heard. A VHF or UHF system still
  needs its band plan typed in on the Systems page (the Unitrunker rows: base frequency, spacing, and offset).
  TrunkDeck does not fill those rows in. Save them, then restart.
* **DMR calls.** While a DMR signal stays in sync, TrunkDeck holds its frequency correction through the short
  gap between voice bursts. Clear voice still plays when the link control never decodes. Encrypted audio stays
  silent. A DMR voice call is listed as soon as the talkgroup is known. TrunkDeck does not wait for a second
  confirmation. A privacy (PI) header at the start of a call does not by itself mean the voice is encrypted.
  The call plays unless that header says it is encrypted.
* **DMR talkgroup ranges.** On a DMR system, Add on the Talkgroups page takes one talkgroup number, or a range
  such as 100-199. You can type 100-199 or 100..199, and a long dash works too. If the high number is first,
  the ends are swapped. The Decimal and Hex columns show both ends. One exact ID in the list still wins over a
  range that contains it, and the ID that was heard is the one shown on the call. On any other kind of system
  a range is refused. A CSV export has a To column at the end. Leave To blank for one ID, or put the last ID
  of the range.
* **Ettus USRP on Windows.** TrunkDeck still loads the USRP driver, but it does not search for a USRP, because
  that search crashes. SDRplay, HackRF, and LimeSDR are still searched. RTL-SDR and Airspy are unchanged. To
  search for a USRP anyway, start TrunkDeck with `-Dtrunkdeck.soapyUhd=true`.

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
  `call-history` folder. Each call has its date, time, talkgroup, radio, frequency, length, signal level and bit errors per frame.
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

## Features

* **Native P25 engine** (written in Java from the TIA-102 standards): Phase 1 control channel (C4FM, and LSM/CQPSK for
  simulcast with automatic selection), Phase 2 TDMA control channels (as some Harris sites use), Phase 1 (IMBE) and
  Phase 2 TDMA (AMBE+2, both slots) voice, encryption and
  emergency flags, priority, talkgroup mute / lockout, radio-ID names (DSD+ `.radios` or CSV import).
* **P25 conventional** (tested on a real system): save a system of fixed channels (from RadioReference when it lists them, or by typing the
  name and the frequencies yourself, with an optional NAC). Press Start the same way as a trunked system. TrunkDeck
  listens on those channels and decodes the P25 voice. Encrypted calls are skipped. Show talkgroups, on the Systems
  page, starts on. Turn it off to name each call from the text after the frequency, so channels that share a talkgroup
  stay apart. The TG column stays blank, and talkgroup mute, favorites, and only-my-list do not apply. A unit-to-unit
  call still shows the radio being called.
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
  double-click to get the full window back. The mouse wheel over that window changes this PC's speaker volume.
  Everything keeps running.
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

1. Unzip **`TrunkDeck-1.7.6-windows.zip`**, open `TrunkDeck\windows` and double-click **`Install.bat`**
   (SmartScreen: *More info → Run anyway*). It downloads the Eclipse Temurin Java runtime into TrunkDeck's own folder
   (checksum-verified) and adds Start Menu and Desktop shortcuts. Installs for your user only, no admin rights needed.
2. **USB driver (once per receiver):** run [Zadig](https://zadig.akeo.ie), *Options → List All Devices*, pick the
   RTL-SDR (*Bulk-In, Interface (Interface 0)*, USB ID `0BDA 2838`) or the Airspy (`1D50 60A1`), choose **WinUSB**,
   *Replace Driver*, then replug the receiver.
3. Start **TrunkDeck** from the Start Menu.

Uninstall: *Settings → Apps → TrunkDeck*.

### Linux (Fedora, Ubuntu, Debian, Mint, Arch, Raspberry Pi OS 64-bit)

```bash
tar xzf TrunkDeck-1.7.6-linux.tar.gz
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
* **Tim** ([@Timjnev](https://github.com/Timjnev)): DMR testing and ideas, including the analog Hold / Scan buttons.
* **phillydjdan** ([@phillydjdan](https://github.com/phillydjdan)): the Display-Only idea
  ([Discussion #15](https://github.com/rcummings14/TrunkDeck/discussions/15)) and DMR testing.
* **kd8bxp** ([@kd8bxp](https://github.com/kd8bxp)): SDRplay testing, the auto-start idea and the Linux line-ending catch.

## License

Copyright (C) 2026 Ray Cummings. TrunkDeck is free software licensed under the GNU General Public License v3.0 or later. See [LICENSE](LICENSE). Versions 1.7.4.1 and earlier were released under the MIT License.
Bundled third-party components keep their own licences (FlatLaf, librtlsdr, libusb, java-lame, JTransforms, ...);
SoapySDR, most SoapySDR modules and the SDRplay API are not bundled (you install them yourself). The Windows release includes the MIT-licensed SDRplay module; the proprietary SDRplay API still comes from SDRplay:
see [NOTICE.txt](NOTICE.txt) and [stage/licenses/THIRD-PARTY.txt](stage/licenses/THIRD-PARTY.txt).
