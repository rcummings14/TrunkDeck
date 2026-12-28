#!/usr/bin/env bash
# Builds app/trunkdeck.jar from source. Needs a JDK 22+ (javac + jar) on PATH (the native engine uses the
# Java Foreign Function & Memory API, final since Java 22). "bash build.sh test" also runs the test suite
# (TEST_OPTS can pass -Djmbe=/path/jmbe.jar -Dtrunkdeck.lib=lib for the voice tests).
set -euo pipefail
cd "$(dirname "$0")"
JAVAC="${JAVAC:-javac}"; JAR="${JAR:-jar}"; JAVA="${JAVA:-java}"
rm -rf build/classes build/test && mkdir -p build/classes build/test
find src -name '*.java' > build/sources.txt
"$JAVAC" --release 22 -encoding UTF-8 -Xlint:-options -cp lib/flatlaf-3.5.4.jar -d build/classes @build/sources.txt
printf 'Main-Class: p25monitor.Main\nClass-Path: flatlaf-3.5.4.jar\nEnable-Native-Access: ALL-UNNAMED\nImplementation-Title: TrunkDeck\nImplementation-Version: 1.7.6\n' > build/manifest.txt
# RadioReference app key (1.6.0): written into the built jar only (never into src/ or the git tree).
# Stored obscured (base64 of the reversed key) - any key inside a distributed binary can be read out.
# A publish build (not `bash build.sh test`) reads a local key file when RR_APP_KEY is unset, so a
# committed package is not missing p25monitor/rr/appkey.dat. RR_APP_KEY_SKIP=1 leaves the key out.
rm -f build/classes/p25monitor/rr/appkey.dat
if [ "${1:-}" != "test" ] && [ "${RR_APP_KEY_SKIP:-}" != "1" ] && [ -z "${RR_APP_KEY:-}" ]; then
  _rr_candidates=()
  [ -n "${APPDATA:-}" ] && _rr_candidates+=("${APPDATA}/TrunkDeck/rr-app-key.txt")
  [ -n "${USERPROFILE:-}" ] && _rr_candidates+=("${USERPROFILE}/AppData/Roaming/TrunkDeck/rr-app-key.txt")
  [ -n "${HOME:-}" ] && _rr_candidates+=("${HOME}/.trunkdeck/rr-app-key.txt")
  _rr_candidates+=(rr-app-key.txt)
  for _rr_file in "${_rr_candidates[@]}"; do
    if [ -f "$_rr_file" ]; then
      RR_APP_KEY=$(tr -d ' \t\r\n' < "$_rr_file")
      if [ -n "${RR_APP_KEY}" ]; then
        echo "RadioReference app key read from a local file for this build (not written to the source tree)"
        break
      fi
    fi
  done
  unset _rr_file _rr_candidates
fi
if [ -n "${RR_APP_KEY:-}" ]; then
  mkdir -p build/classes/p25monitor/rr
  K=$(printf '%s' "$RR_APP_KEY" | tr -d ' \t\r\n'); R=""; for ((i=${#K}-1; i>=0; i--)); do R+="${K:i:1}"; done   # reversed (plain bash: Git Bash has no rev)
  printf '%s' "$R" | base64 | tr -d '\r\n' > build/classes/p25monitor/rr/appkey.dat; unset K R
  echo "RadioReference app key from RR_APP_KEY built into build/trunkdeck.jar (not written to the source tree)"
fi
mkdir -p build/classes/p25monitor/fonts
cp fonts/Orbitron-Bold.ttf fonts/Rajdhani-Bold.ttf build/classes/p25monitor/fonts/
"$JAR" cfm build/trunkdeck.jar build/manifest.txt -C build/classes .
echo "Built build/trunkdeck.jar  (copy it to app/ next to flatlaf-3.5.4.jar; the other lib/*.jar files go to app/lib/)"
if [ "${1:-}" = "test" ]; then
  # Java on Windows (Git Bash) separates classpath entries with ';', everywhere else with ':'
  case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) CPS=';'; RTLLIB=stage/native/windows-x64/rtlsdr.dll; HERE="$(pwd -W)" ;; *) CPS=':'; RTLLIB=../app/native/linux-x64/librtlsdr.so; HERE="$PWD" ;; esac
  # tests get their own temp folder: some check that they leave no temp files, and the system one may hold locked folders
  mkdir -p build/tmp; TEST_OPTS="${TEST_OPTS:-} -Djava.io.tmpdir=$HERE/build/tmp"
  find test -name '*.java' > build/tests.txt
  "$JAVAC" --release 22 -encoding UTF-8 -cp build/classes${CPS}lib/flatlaf-3.5.4.jar -d build/test @build/tests.txt
  "$JAVA" --enable-native-access=ALL-UNNAMED ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.NativeTests
  "$JAVA" -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.OpenMhzTests
  "$JAVA" -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.BroadcastifyCallsTests
  "$JAVA" --enable-native-access=ALL-UNNAMED -Dtrunkdeck.lib=lib -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.RdioScannerTests   # Rdio Scanner uploads (1.4.8); -Djmbe=<jmbe jar> adds the real-engine upload checks
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.DisplayBarsTests   # bar colours (1.4.9)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.DisplayColorTests   # every custom colour and preset reaches the panel
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.dmr.DmrDecoderTests   # DMR decoder on test-transmitter signals (both slots, alias, noise, colour code, Tier III grant, AMBE)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.DmrFllTests   # a DMR channel holds its frequency between transmissions; the measured offset is the decoder's
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.XptEngineTests   # Hytera XPT: a roaming tuner moves over the free repeater and hears the call that starts there
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.DmrNumberedChannelTests   # DMR Tier III on one receiver: calls on numbered channels are heard (#54)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.sdr.IqFileTests   # I/Q recordings: WAV and RF64 (SDR#, SDR++ long recordings)
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.FilePlaybackTests   # an I/Q recording centred on its channel plays (no DC guard for files)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.ysf.YsfDecoderTests   # Yaesu System Fusion: FICH, data channel, DN / VW / V/D mode 1 voice, callsigns, noise
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.FusionEngineTests   # a Fusion recording: DN and VW calls with callsign, DG-ID and voice
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.ControlIqTests   # Engine page "Record control channel": the locked control channel saved as I/Q that decodes again
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.FixedRecorderTests   # Record voice-channel I/Q on a conventional system: the level starts it, the seconds before are kept
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.DmrEngineTests   # DMR calls per slot, emergency, encryption, private grants (1.7.6)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nxdn.NxdnTests   # NXDN test transmitter: coding, frames, layer 3 messages
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.nxdn.NxdnDecoderTests   # NXDN decoder: NXDN48/96 calls, voice, deviation, noise, control channel
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.NxdnEngineTests   # NXDN calls in the engine, Type-C channel resolution (1.7.6)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.NxdnTrunkTests   # NXDN trunking on simulated receivers: second receiver, search during a call, counters
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.WeakSignalTests   # P25 voice from weak, fading and distorted signals
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.OffChannelTests   # P25 calls that begin while the filter is off the channel, neighbouring channels
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.NxdnSystemsPageTests   # Systems page NXDN channel table (1.7.6)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.analog.AnalogTests   # analog FM squelch, every CTCSS tone, tone squelch (1.7.6)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.analog.SquelchToneTests   # adjustable analog squelch level, CTCSS tone formats (206.5 PL, 206,5)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.motorola.Type2Tests   # Motorola Type II control channel: OSW coding, 3600 bit/s FSK receiver, band plans, grants
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.Type2EngineTests   # Type II grants -> analog / P25 calls, saved band plan, RadioReference type
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.RadioListTests   # every radio that talks on a call stays in its log line (1.7.6)
  "$JAVA" -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/slf4j-api-2.0.7.jar p25monitor.edacs.EdacsTests   # EDACS control channel (BCH, framing, 9600 bit/s receiver, messages), ProVoice frames; -Dtrunkdeck.jmbe=<jmbe jar> adds the JMBE check
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.EdacsEngineTests   # EDACS grants -> analog / ProVoice calls, dotting, saved settings, RadioReference type
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.AnalogEngineTests   # analog calls, channel tones (1.7.6)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.SignalMeterTests   # control-channel signal meter: scale, text, glass
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.ControlSignalTests   # control-tuner level only; no invented reading
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.DisplayOnlyTests   # Display only logic (1.5.0; the window part needs a display)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.lan.LanTests   # home-network page: switch, password, private addresses, real start/stop/mute
  "$JAVA" -Dtrunkdeck.lib=lib -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.SpeakerIsolationTests
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.SpeakerQueueTests   # speaker Queue mode (1.4.2)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.QueueDisplayTests
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.StuckLightTests   # call light goes dark in Mix / Queue when audio arrives after a call ended (1.7.6)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.SelfHealTests   # self-healing sample processing (1.4.3)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.SoakTests   # long-run sample clock, USB stall and diagnostic log
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.UsbWatchTests   # conventional carriers do not restart USB; a real stall still does
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.ControlRecoveryTests   # a control channel heard but unreadable comes back by itself; an idle second one is no fault
  "$JAVA" -Dtrunkdeck.lib=lib -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.LiveTalkgroupTests   # live talkgroup edits, feeds stay connected (1.4.4)
  "$JAVA" -Dtrunkdeck.lib=lib -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.FeedTagTests   # now-playing tags on feeds (1.5.1)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.rr.RrTests   # RadioReference setup against a mock SOAP server (1.6.0)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.rr.RrAllSystemsTests   # RadioReference import of every decodable system type (1.7.6)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.rr.ChannelTableTests   # a pasted frequency table (RadioReference page, CHIRP CSV, spreadsheet) becomes channels
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.dsp.PpmMeterTests   # PPM calibration popup: waterfall rows, signal centre, no signal from noise
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.CallHistoryTests   # call log: CSV export and daily history for Excel, saved column layout
  "$JAVA" --enable-native-access=ALL-UNNAMED -Dtrunkdeck.lib=lib -Djava.awt.headless=true -Dtrunkdeck.src=. ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.SoapyTests   # SDRplay/HackRF/LimeSDR/USRP via SoapySDR with simulated modules (1.7.0); -Dsoapy.prefix=<conda env with SoapySDR 0.8 + g++> (default $CONDA_PREFIX), skipped otherwise
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.P25MessageTests   # PDU / AMBTC grants, voice-channel group updates, more LC and TSBK messages (1.7.6)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.p25.CodeTablesTests   # coding tables built from the TIA-102 standards = the earlier tables (1.4.6)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.p25.P2AliasTests   # Motorola talker alias on Phase 2 (MAC 0x91 / 0x95)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.nativeengine.TdmaControlTests   # P25 Phase 2 TDMA control channel (LCCH)
  "$JAVA" -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.ViewModeTests   # Simple / Advanced view, colours, scan animation (1.4.5; needs a display, skipped when headless)
  "$JAVA" -Dtrunkdeck.lib=lib -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.PlaybackTests   # in-app playback of saved MP3/WAV calls (the window part needs a display)
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.RecordingFolderTests   # chosen recordings folder, fallback, and playback of older folders
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.AutoStartTests   # auto-start when TrunkDeck opens: one system, saved, countdown wording
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.ProfileTests   # each window is its own profile: separate settings and dongles, one lock per profile
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.SystemFinderTests   # find systems near me: sweep, always-on carriers, name a simulated P25 control channel
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test p25monitor.rr.RrMatchTests   # match a heard control channel to a RadioReference system
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.lan.TouchTests   # Display only touch buttons: mute all, touch-only muted list, hold; the home-network page does not have them
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.TalkgroupColorTests   # optional live colour, saved with the talkgroup list, readable text
  "$JAVA" -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.TrayTests   # system tray (1.4.7): logic always; window and real tray parts need a display / a tray
  "$JAVA" --enable-native-access=ALL-UNNAMED -Dtrunkdeck.librtlsdr=$RTLLIB ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.sdr.RtlHealTests   # (1.4.3; skipped if librtlsdr is not loadable)
  "$JAVA" ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.AirspyFuzz 30   # Airspy DSP chain fuzz / stress (1.4.3)
  "$JAVA" -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.RealEotTests
  "$JAVA" -Dtrunkdeck.lib=lib ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.FeedTests   # needs ffmpeg/ffprobe (skipped otherwise)
  TD_TMP=$(mktemp -d)   # Airspy R2 (1.4.0): simulated USB device, never touches ~/.trunkdeck
  "$JAVA" -Djava.awt.headless=true -Dtrunkdeck.profile=$TD_TMP/rp ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.RadioAliasTests   # radio names (1.4.1); -DradiosFile=<your DSD+ .radios> to test a real file
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.TalkgroupShareTests   # one talkgroup list for every site of a radio system
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.ConventionalTests   # P25 conventional: setup, fixed channels, NAC, encrypted skip, monitor caption
  "$JAVA" --enable-native-access=ALL-UNNAMED -Dtrunkdeck.lib=lib -Djava.awt.headless=true -Dtrunkdeck.profile=$TD_TMP/p ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.AirspyTests
  "$JAVA" -Djava.awt.headless=true ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.AirspyMiniTests   # Airspy Mini rates, name, window and filter bank
  "$JAVA" --enable-native-access=ALL-UNNAMED -Dtrunkdeck.lib=lib -Djava.awt.headless=true -Dtrunkdeck.profile=$TD_TMP/p ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.nativeengine.AirspyBench
  "$JAVA" --enable-native-access=ALL-UNNAMED -Dtrunkdeck.lib=lib -Djava.awt.headless=true -Dtrunkdeck.home=$TD_TMP -Dtrunkdeck.profile=$TD_TMP/p ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.WidebandSite airspy
  "$JAVA" --enable-native-access=ALL-UNNAMED -Dtrunkdeck.lib=lib -Djava.awt.headless=true -Dtrunkdeck.home=$TD_TMP -Dtrunkdeck.profile=$TD_TMP/p ${TEST_OPTS:-} -cp build/classes${CPS}build/test${CPS}lib/flatlaf-3.5.4.jar p25monitor.WidebandSite mixed
fi
