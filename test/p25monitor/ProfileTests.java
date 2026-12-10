package p25monitor;

import p25monitor.lan.LanSecret;
import p25monitor.sdr.RtlSdr;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Each window is its own profile: separate settings and dongles, and one lock so a second
 * window cannot open the same profile. Uses a temporary library only.
 */
public final class ProfileTests {
    static int pass, fail;
    static void check(boolean ok, String what) {
        if (ok) { pass++; System.out.println("  ok   " + what); }
        else { fail++; System.out.println("  FAIL " + what); }
    }

    public static void main(String[] a) throws Exception {
        String oldHome = System.getProperty("user.home");
        String oldProfile = System.getProperty("trunkdeck.profile");
        String oldLibrary = System.getProperty("trunkdeck.library");
        String oldRecRoot = System.getProperty("trunkdeck.recordings.root");
        Path root = Files.createTempDirectory("profile-tests");
        Path home = root.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        Path library = root.resolve("library");
        Files.createDirectories(library);
        List<Profiles.Held> holds = new ArrayList<>();
        try {
            seed(library);
            Path city = Profiles.create(library, "City");
            checkCity(library, city);
            Path county = Profiles.duplicate(library, library, "County");
            checkCounty(library, county);
            changeRootRole(library, county);
            portCases(root);
            locks(library, county, holds);
            names(library, city);
            libraries(library, city, root);
            tuners();
            reserved(root);
            slugBang(library);
            appBind(home, city, library);
            rolesAndLibrary(library, home);
            openClaims(library, city, home);
            release(home, library, holds);
            corrupt(root);
            missingLibrary(root);
            renameFileOnly(library, city);
            deletes(root, library, city);
        } finally {
            for (Profiles.Held held : holds) if (held != null) held.close();
            if (oldHome == null) System.clearProperty("user.home");
            else System.setProperty("user.home", oldHome);
            if (oldProfile == null) System.clearProperty("trunkdeck.profile");
            else System.setProperty("trunkdeck.profile", oldProfile);
            if (oldLibrary == null) System.clearProperty("trunkdeck.library");
            else System.setProperty("trunkdeck.library", oldLibrary);
            if (oldRecRoot == null) System.clearProperty("trunkdeck.recordings.root");
            else System.setProperty("trunkdeck.recordings.root", oldRecRoot);
            deleteTree(root);
        }
        System.out.println("ProfileTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static void seed(Path library) throws IOException {
        Properties settings = new Properties();
        settings.setProperty("native.tuner.snABC.role", "control");
        store(library, settings);
        Path system = library.resolve("systems").resolve("zz-only");
        Files.createDirectories(system);
        Files.writeString(system.resolve("system.properties"), "name=Only\n", StandardCharsets.UTF_8);
        Files.writeString(library.resolve("streams.properties"), "name=Calls\n", StandardCharsets.UTF_8);
        Files.createDirectories(library.resolve("logs"));
        Files.writeString(library.resolve("logs").resolve("trunkdeck.log"), "log\n", StandardCharsets.UTF_8);
        Files.writeString(library.resolve("rr-app-key.txt"), "not-a-real-key\n", StandardCharsets.UTF_8);
        Files.writeString(library.resolve(".instance.lock"), "held-elsewhere\n", StandardCharsets.UTF_8);
        Files.createDirectories(library.resolve("jmbe"));
        Files.writeString(library.resolve("jmbe").resolve("codec.jar"), "jar\n", StandardCharsets.UTF_8);
        Files.createDirectories(library.resolve("rr-cache"));
        Files.writeString(library.resolve("rr-cache").resolve("page"), "cache\n", StandardCharsets.UTF_8);
        Files.writeString(library.resolve("rr-login.properties"), "user=tester\n", StandardCharsets.UTF_8);
        Files.writeString(library.resolve("remote-display.properties"), "host=127.0.0.1\n", StandardCharsets.UTF_8);
    }

    static void checkCity(Path library, Path city) throws IOException {
        check(city.getFileName().toString().equals("city"), "City folder is city");
        check(same(city, library.resolve("profiles").resolve("city")), "City lives under profiles");
        Properties p = load(city.resolve("settings.properties"));
        check("City".equals(p.getProperty(Profiles.NAME_KEY)), "City stores its name");
        check("8788".equals(p.getProperty(LanSecret.PORT)), "City takes the next home-network port");
        Path recordings = Paths.get(p.getProperty("recordings.dir"));
        check(recordings.equals(App.defaultRecordingDir().resolve("city")), "City recordings path");
        check(!Files.exists(recordings), "creating a profile does not create the recordings folder");
        check(p.getProperty("presetsInstalled") == null, "a new profile still gets first-run presets");
        check(p.getProperty("native.tuner.snABC.role") == null, "a new profile has no dongle choices");
        check(!Files.exists(city.resolve("systems")), "a new profile has no systems");
    }

    static void checkCounty(Path library, Path county) throws IOException {
        check(county.getFileName().toString().equals("county"), "County folder is county");
        Properties p = load(county.resolve("settings.properties"));
        check("County".equals(p.getProperty(Profiles.NAME_KEY)), "County stores its name");
        check("control".equals(p.getProperty("native.tuner.snABC.role")), "a copy keeps the dongle role");
        check("8789".equals(p.getProperty(LanSecret.PORT)), "County takes the next free port after City");
        Path recordings = Paths.get(p.getProperty("recordings.dir"));
        check(recordings.equals(App.defaultRecordingDir().resolve("county")), "County recordings path");
        check(!Files.exists(recordings), "a copy does not create the recordings folder");
        check(text(county.resolve("systems").resolve("zz-only").resolve("system.properties")).equals("name=Only\n"), "a copy keeps the system");
        check(text(county.resolve("streams.properties")).equals("name=Calls\n"), "a copy keeps streams");
        check(text(county.resolve("rr-login.properties")).equals("user=tester\n"), "a copy keeps the RadioReference login");
        check(text(county.resolve("remote-display.properties")).equals("host=127.0.0.1\n"), "a copy keeps the remote display");
        check(!Files.exists(county.resolve("logs")), "a copy leaves logs behind");
        check(!Files.exists(county.resolve("rr-app-key.txt")), "a copy leaves the app key behind");
        check(!Files.exists(county.resolve(".instance.lock")), "a copy leaves the lock behind");
        check(!Files.exists(county.resolve("jmbe")), "a copy leaves the codec folder behind");
        check(!Files.exists(county.resolve("rr-cache")), "a copy leaves the RadioReference cache behind");
        check(!Files.exists(county.resolve("profiles")), "a copy does not nest profiles");
        check(same(Profiles.libraryOf(county), library), "County belongs to the library");
    }

    static void changeRootRole(Path library, Path county) throws IOException {
        Properties root = load(library.resolve("settings.properties"));
        root.setProperty("native.tuner.snABC.role", "voice");
        store(library, root);
        Properties copy = load(county.resolve("settings.properties"));
        check("control".equals(copy.getProperty("native.tuner.snABC.role")), "changing Main does not change the copy");
    }

    static void portCases(Path root) throws IOException {
        Path only = root.resolve("only-root");
        Files.createDirectories(only);
        store(only, new Properties());
        Path first = Profiles.duplicate(only, only, "First");
        check("8788".equals(load(first.resolve("settings.properties")).getProperty(LanSecret.PORT)), "the first copy takes 8788");

        Path high = root.resolve("port-9000");
        Files.createDirectories(high);
        Properties settings = new Properties();
        settings.setProperty(LanSecret.PORT, "9000");
        store(high, settings);
        Path town = Profiles.create(high, "Town");
        check(load(town.resolve("settings.properties")).getProperty(LanSecret.PORT) == null, "8787 stays omitted when it is free");
    }

    static void locks(Path library, Path county, List<Profiles.Held> holds) throws IOException {
        Profiles.Held rootHold = Profiles.tryLock(library);
        holds.add(rootHold);
        check(rootHold != null, "Main locks");
        Profiles.Held busy = Profiles.tryLock(library);
        check(busy == null, "a second lock on the same profile is busy");
        Profiles.Held countyHold = Profiles.tryLock(county);
        holds.add(countyHold);
        check(countyHold != null, "another profile locks while Main is open");
        Profiles.Entry main = null, city = null;
        for (Profiles.Entry entry : Profiles.list(library)) {
            if (entry.name.equals("Main")) main = entry;
            if (entry.name.equals("City")) city = entry;
        }
        check(main != null && main.inUse, "the open profile is marked in use");
        check(city != null && !city.inUse, "a closed profile stays available");
        rootHold.close();
        holds.remove(rootHold);
        Profiles.Held again = Profiles.tryLock(library);
        holds.add(again);
        check(again != null, "Main locks again after it is closed");
        again.close();
        holds.remove(again);
        countyHold.close();
        holds.remove(countyHold);
    }

    static void names(Path library, Path city) throws IOException {
        check("Main".equals(Profiles.checkName(library, library, "Main")), "keeping Main is allowed");
        check("Main".equals(Profiles.checkName(library, library, "  Main  ")), "keeping Main trims the typed name");
        check("city".equals(Profiles.checkName(library, city, "city")), "keeping the current name ignores case");
        check("City".equals(Profiles.checkName(library, city, "  City  ")), "the current name comes back trimmed");
        String sixty = "a".repeat(60);
        check(sixty.equals(Profiles.checkName(library, null, sixty)), "60 characters is allowed");
        expect(library, "   ", "Type a profile name.");
        expect(library, "a".repeat(61), "That name is too long.");
        expect(library, "City\n", "That name cannot use more than one line.");
        expect(library, "  Name\r", "That name cannot use more than one line.");
        expect(library, "city", "A profile named City already exists.");
        Path missing = library.resolve("profiles").resolve("not-a-profile");
        try {
            Profiles.checkName(library, missing, "City");
            check(false, "another folder cannot reuse City");
        } catch (IllegalArgumentException ex) {
            check("A profile named City already exists.".equals(ex.getMessage()), "the message uses the existing name");
        }
    }

    static void expect(Path library, String typed, String message) {
        try {
            Profiles.checkName(library, null, typed);
            check(false, "expected rejection of [" + typed.replace("\n", "\\n").replace("\r", "\\r") + "]");
        } catch (IllegalArgumentException ex) {
            check(message.equals(ex.getMessage()), "rejected: " + message);
        } catch (IOException ex) {
            check(false, "name check failed: " + ex.getMessage());
        }
    }

    static void libraries(Path library, Path city, Path root) {
        check(same(Profiles.libraryOf(city), library), "a profiles folder points at the library");
        check(same(Profiles.libraryOf(library), library), "Main is its own library");
        Path side = root.resolve("TrunkDeck-1.7.5");
        check(same(Profiles.libraryOf(side), side), "a side-by-side folder is its own library");
    }

    static void tuners() {
        Properties p = new Properties();
        p.setProperty("native.tuner.snABC.role", "control");
        p.setProperty("native.tuner.idx0.role", "off");
        p.setProperty("native.tuner.airspy-DEADBEEF.role", "voice");
        p.setProperty("native.tuner.soapy-sdrplay-123.role", "auto");
        String summary = Profiles.tunerSummary(p);
        check(summary.equals("Airspy DEADBEEF, RTL ABC, sdrplay 123"), "dongle summary lists chosen roles");
        check(!summary.contains("RTL 0"), "an off dongle is left out");
        check(Profiles.tunerSummary(new Properties()).equals("no dongles chosen"), "no roles means no dongles chosen");
        check(Profiles.tunerSummary(null).equals("no dongles chosen"), "missing settings means no dongles chosen");
    }

    static void reserved(Path root) throws IOException {
        Path library = root.resolve("reserved");
        Files.createDirectories(library);
        Path dir = Profiles.create(library, "CON");
        check("con-2".equals(dir.getFileName().toString()), "a reserved name gets a suffix");
        check(Files.isDirectory(dir), "the suffixed folder is a real directory");
        Path recordings = Paths.get(load(dir.resolve("settings.properties")).getProperty("recordings.dir"));
        check("con-2".equals(recordings.getFileName().toString()), "recordings use the real folder name");
        check(recordings.equals(App.defaultRecordingDir().resolve("con-2")), "recordings path is con-2");
    }

    static void slugBang(Path library) throws IOException {
        Path bang = Profiles.create(library, "City!");
        check("city-2".equals(bang.getFileName().toString()), "City! slugs to city-2");
        check("City!".equals(load(bang.resolve("settings.properties")).getProperty(Profiles.NAME_KEY)), "the display name keeps its punctuation");
    }

    static void appBind(Path home, Path city, Path library) {
        System.setProperty("trunkdeck.profile", library.toString());
        App followed = new App(home);
        check(same(followed.profile, library), "one-arg App follows trunkdeck.profile");
        System.setProperty("trunkdeck.profile", library.resolve("somewhere-else").toString());
        App bound = new App(home, city);
        check(same(bound.profile, city), "two-arg App uses the given folder");
        check("Main".equals(bound.profileLabel()), "an unloaded profile reads as Main");
        bound.settings.setProperty(Profiles.NAME_KEY, "   ");
        check("Main".equals(bound.profileLabel()), "a blank name stays Main");
        bound.settings.setProperty(Profiles.NAME_KEY, " City ");
        check("City".equals(bound.profileLabel()), "the window label reads profile.name");
        App main = new App(home, library);
        check("Main".equals(main.profileLabel()), "an unset name stays Main");
        System.setProperty("trunkdeck.profile", "");
        App blank = new App(home);
        check(same(blank.profile, Paths.get("")), "a blank property still wins");
        System.clearProperty("trunkdeck.profile");
    }

    static void rolesAndLibrary(Path library, Path home) throws IOException {
        Path metro = Profiles.create(library, "Metro");
        Map<String, String> roles = new LinkedHashMap<>();
        roles.put("snABC", "auto");
        roles.put("idx0", "off");
        Profiles.setTunerRoles(metro, roles);
        Properties saved = load(metro.resolve("settings.properties"));
        check("auto".equals(saved.getProperty("native.tuner.snABC.role")), "a chosen dongle is saved as auto");
        check("off".equals(saved.getProperty("native.tuner.idx0.role")), "an unchecked dongle is saved as off");
        check("Metro".equals(saved.getProperty(Profiles.NAME_KEY)), "dongle choices keep the profile name");
        check("auto".equals(Profiles.savedRole(metro, "snABC")), "saved role reads back");
        check("".equals(Profiles.savedRole(metro, "missing")), "a missing dongle role reads blank");
        Properties root = load(library.resolve("settings.properties"));
        root.setProperty("native.tuner.idx0.role", "off");
        store(library, root);
        Profiles.Held hold = Profiles.tryLock(library);
        try {
            Map<String, String> used = Profiles.tunersInUse(library);
            check("Main".equals(used.get("snABC")), "an open profile's dongle is marked in use");
            check(!used.containsKey("idx0"), "an off dongle is not marked in use");
        } finally { if (hold != null) hold.close(); }
        Path recRoot = library.resolve("rec-root");
        System.setProperty("trunkdeck.recordings.root", recRoot.toString());
        try {
            Path shore = Profiles.create(library, "Shore");
            Path recordings = Paths.get(load(shore.resolve("settings.properties")).getProperty("recordings.dir"));
            check(recordings.equals(recRoot.resolve("shore")), "a new profile uses the recordings root");
            check(!Files.exists(recordings), "the recordings root is not created with the profile");
        } finally { System.clearProperty("trunkdeck.recordings.root"); }
        System.setProperty("trunkdeck.library", library.toString());
        try {
            check(same(App.startupLibrary(), library), "the startup list follows trunkdeck.library");
            System.clearProperty("trunkdeck.profile");
            App plain = new App(home);
            check(same(plain.profile, App.defaultLibrary()), "a library does not replace the usual folder");
        } finally { System.clearProperty("trunkdeck.library"); }
        check(same(App.startupLibrary(), App.defaultLibrary()), "the startup list uses the usual folder");
    }

    static void openClaims(Path library, Path city, Path home) throws IOException {
        Profiles.setOpenTuners(null, List.of("snX"));
        check(Profiles.tunersOpenElsewhere(null, null).isEmpty(), "a missing library hides nothing");
        List<String> messy = new ArrayList<>();
        messy.add(" snHELD ");
        messy.add(null);
        messy.add("");
        messy.add("bad\nkey");
        messy.add("bad\rkey");
        messy.add("idx9");
        messy.add("snHELD");
        messy.add("  ");
        Profiles.setOpenTuners(city, messy);
        check("snHELD\nidx9\n".equals(text(city.resolve(Profiles.OPEN_TUNERS))), "open tuners are one trimmed key per line");
        check(Profiles.tunersOpenElsewhere(library, null).isEmpty(), "a claim is ignored when that window is not open");
        Profiles.setOpenTuners(library, List.of("idx0"));
        Profiles.Held rootHold = Profiles.tryLock(library);
        Profiles.Held cityHold = Profiles.tryLock(city);
        try {
            check(rootHold != null && cityHold != null, "both profiles can be locked for the claim check");
            Map<String, String> seen = Profiles.tunersOpenElsewhere(library, library);
            check("City".equals(seen.get("snHELD")), "another open window's tuner is named");
            check("City".equals(seen.get("idx9")), "each claimed key names that window");
            check(!seen.containsKey("idx0"), "this window still shows the tuners it has open");
            Map<String, String> used = Profiles.tunersInUse(library);
            check(!used.containsKey("snHELD"), "a claim file does not mark a dongle in use");
            Profiles.setOpenTuners(city, List.of("sn101\t0", "snHELD\t3", "idx9"));
            check("sn101\t0\nsnHELD\t3\nidx9\n".equals(text(city.resolve(Profiles.OPEN_TUNERS))), "an RTL claim keeps the enumeration index");
            Map<String, String> indexed = Profiles.tunersOpenElsewhere(library, library);
            check("City".equals(indexed.get("sn101")), "an index suffix is still the serial key");
            check("City".equals(indexed.get("snHELD")), "a tabbed claim is still the serial key");
            check(!indexed.containsKey("sn101\t0"), "the index suffix is not its own key");
            check(!indexed.containsKey("snHELD\t3"), "a tabbed line is not its own key");
            Map<Integer, String> byIndex = Profiles.rtlClaimsByIndex(library, library);
            check("sn101".equals(byIndex.get(0)), "index 0 points at the serial key");
            check("snHELD".equals(byIndex.get(3)), "index 3 points at the serial key");
            check(Profiles.rtlClaimsByIndex(library, city).isEmpty(), "this window's own index claims are not hidden");
            RtlSdr.Info blank = new RtlSdr.Info();
            blank.index = 0;
            blank.serial = "";
            RtlSdr.Info heldBlank = new RtlSdr.Info();
            heldBlank.index = 3;
            heldBlank.serial = "";
            List<RtlSdr.Info> rows = new ArrayList<>();
            rows.add(blank);
            rows.add(heldBlank);
            Profiles.restoreClaimedRtlSerials(rows, library, library);
            check("101".equals(blank.serial) && "sn101".equals(blank.key()), "a blank serial at a claimed index is restored");
            check("HELD".equals(heldBlank.serial) && "snHELD".equals(heldBlank.key()), "a tabbed claim restores that serial");
            RtlSdr.Info readable = new RtlSdr.Info();
            readable.index = 0;
            readable.serial = "555";
            Profiles.restoreClaimedRtlSerials(List.of(readable), library, library);
            check("555".equals(readable.serial), "a readable serial is not replaced from the index");
            RtlSdr.Info placeholder = new RtlSdr.Info();
            placeholder.index = 0;
            placeholder.serial = "00000001";
            Profiles.restoreClaimedRtlSerials(List.of(placeholder), library, library);
            check("00000001".equals(placeholder.serial), "a placeholder serial stays an index key");
            RtlSdr.Info already = new RtlSdr.Info();
            already.index = 1;
            already.serial = "101";
            RtlSdr.Info duplicate = new RtlSdr.Info();
            duplicate.index = 0;
            duplicate.serial = "";
            List<RtlSdr.Info> both = new ArrayList<>();
            both.add(already);
            both.add(duplicate);
            Profiles.restoreClaimedRtlSerials(both, library, library);
            check("101".equals(already.serial), "a dongle that already reads the serial stays");
            check(duplicate.serial.isBlank(), "a blank row does not copy a serial that is already listed");
            Profiles.setOpenTuners(city, List.of("idx9\t9"));
            RtlSdr.Info idxBlank = new RtlSdr.Info();
            idxBlank.index = 9;
            idxBlank.serial = "";
            Profiles.restoreClaimedRtlSerials(List.of(idxBlank), library, library);
            check(idxBlank.serial.isBlank(), "an index claim does not invent a serial");
            check(!Profiles.tunersOpenElsewhere(library, library).containsKey("idx9\t9"), "an index suffix on an index key is not its own key");
        } finally {
            if (cityHold != null) cityHold.close();
            if (rootHold != null) rootHold.close();
        }
        check(Profiles.rtlClaimsByIndex(library, null).isEmpty(), "an index claim is ignored when that window is not open");
        Path copy = Profiles.duplicate(library, city, "Claim Copy");
        check(!Files.exists(copy.resolve(Profiles.OPEN_TUNERS)), "a saved copy does not keep the open-tuner list");
        Files.writeString(city.resolve(Profiles.OPEN_TUNERS + ".tmp"), "leftover\n", StandardCharsets.UTF_8);
        Profiles.setOpenTuners(city, List.of());
        check(!Files.exists(city.resolve(Profiles.OPEN_TUNERS)), "an empty list removes the open-tuner file");
        check(!Files.exists(city.resolve(Profiles.OPEN_TUNERS + ".tmp")), "an empty list removes a leftover temp file");
        Files.writeString(library.resolve(Profiles.OPEN_TUNERS), "snLEFT\n", StandardCharsets.UTF_8);
        Profiles.Held held = Profiles.tryLock(library);
        try {
            App app = new App(home, library);
            app.profileHold = held;
            app.releaseProfile();
            check(app.profileHold == null, "closing the window clears the hold");
            check(!Files.exists(library.resolve(Profiles.OPEN_TUNERS)), "closing the window removes its open-tuner list");
            Profiles.Held again = Profiles.tryLock(library);
            check(again != null, "closing the window frees the profile");
            if (again != null) again.close();
        } finally { if (held != null) held.close(); }
    }

    static void release(Path home, Path library, List<Profiles.Held> holds) throws IOException {
        Profiles.Held held = Profiles.tryLock(library);
        holds.add(held);
        App app = new App(home, library);
        app.profileHold = held;
        app.releaseProfile();
        check(app.profileHold == null, "release clears the hold");
        Profiles.Held again = Profiles.tryLock(library);
        holds.add(again);
        check(again != null, "release lets the profile lock again");
        app.releaseProfile();
        if (again != null) { again.close(); holds.remove(again); }
        holds.remove(held);
    }

    static void corrupt(Path root) throws IOException {
        Path library = root.resolve("corrupt");
        Files.createDirectories(library);
        Files.writeString(library.resolve("settings.properties"), "x=\\" + "uZZZZ\n", StandardCharsets.UTF_8);
        boolean threw = false;
        try { Profiles.list(library); }
        catch (IOException ex) { threw = true; }
        check(threw, "a corrupt settings file fails the profile list");
    }

    static void missingLibrary(Path root) throws IOException {
        Path missing = root.resolve("no-such-library");
        check(!Files.exists(missing), "the missing library is absent");
        check("Only".equals(Profiles.checkName(missing, null, "Only")), "a missing library still accepts a name");
        check(!Files.exists(missing), "checking a name does not create the library");
        check(!Files.exists(missing.resolve(".instance.lock")), "checking a name does not create a lock");
        check(!Files.exists(missing.resolve("profiles")), "checking a name does not create profiles");
    }

    static void deletes(Path root, Path library, Path city) throws IOException {
        Path outside = root.resolve("outside-recordings");
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("keep.txt"), "keep\n", StandardCharsets.UTF_8);
        refused(library, library, "The usual profile stays. Delete a saved copy instead.", "the usual profile is refused");
        check(Files.exists(library.resolve("settings.properties")), "refusing the usual profile leaves it in place");
        refused(library, outside, "That profile cannot be deleted.", "a folder outside profiles is refused");
        Path escape = library.resolve("profiles").resolve("city").resolve("..").resolve("..").resolve("outside-recordings");
        refused(library, escape, "That profile cannot be deleted.", "a path that leaves profiles is refused");
        Path upToLibrary = library.resolve("profiles").resolve("city").resolve("..").resolve("..");
        refused(library, upToLibrary, "The usual profile stays. Delete a saved copy instead.", "a path back to the usual profile is refused");
        check(Files.exists(outside.resolve("keep.txt")), "a refused delete leaves the outside folder");

        Path file = library.resolve("profiles").resolve("not-a-folder");
        Files.writeString(file, "x\n", StandardCharsets.UTF_8);
        refused(library, file, "That profile cannot be deleted.", "a file under profiles is refused");
        check(Files.exists(file), "a refused file stays");

        Path spare = Profiles.create(library, "Spare");
        Files.createDirectories(spare.resolve("systems").resolve("site"));
        Files.writeString(spare.resolve("systems").resolve("site").resolve("system.properties"), "name=Site\n", StandardCharsets.UTF_8);
        Files.createDirectories(spare.resolve("logs"));
        Files.writeString(spare.resolve("logs").resolve("trunkdeck.log"), "log\n", StandardCharsets.UTF_8);
        Path recordings = Paths.get(load(spare.resolve("settings.properties")).getProperty("recordings.dir"));
        Files.createDirectories(recordings);
        Files.writeString(recordings.resolve("call.wav"), "audio\n", StandardCharsets.UTF_8);
        boolean linked = false;
        try {
            Files.createSymbolicLink(spare.resolve("leak"), outside);
            linked = Files.isSymbolicLink(spare.resolve("leak"));
        } catch (IOException | UnsupportedOperationException ex) { linked = false; }

        Profiles.Held locked = Profiles.tryLock(spare);
        check(locked != null, "Spare locks");
        refused(library, spare, "That profile is already open in another TrunkDeck window.", "an open profile is refused");
        check(Files.isDirectory(spare), "an open profile stays");
        check(Files.exists(spare.resolve("systems").resolve("site").resolve("system.properties")), "an open profile keeps its system");
        if (locked != null) locked.close();

        Profiles.delete(library, spare);
        check(!Files.exists(spare), "delete removes a saved copy that is not open");
        check(Files.exists(recordings.resolve("call.wav")), "deleting a profile keeps its recordings");
        check(Files.exists(outside.resolve("keep.txt")), "delete leaves a folder outside profiles");
        if (linked) check(!Files.exists(spare.resolve("leak")) && Files.isDirectory(outside), "delete removes a link and not its target");
        check(Files.isDirectory(city), "delete leaves the other profile");
        check(Files.isDirectory(library.resolve("profiles").resolve("county")), "delete leaves a second saved copy");
        check(Files.exists(library.resolve("settings.properties")), "delete leaves the usual profile");
        check(Files.exists(library.resolve("systems").resolve("zz-only").resolve("system.properties")), "delete leaves the usual profile's systems");
        check(Files.exists(file), "delete leaves an unrelated file under profiles");

        Path heldCopy = Profiles.create(library, "Held Copy");
        Files.writeString(heldCopy.resolve("streams.properties"), "name=Keep\n", StandardCharsets.UTF_8);
        Profiles.Held own = Profiles.tryLock(heldCopy);
        try { Profiles.deleteHeld(library, heldCopy, null); check(false, "delete without the hold is refused"); }
        catch (IOException ex) {
            check("That profile is already open in another TrunkDeck window.".equals(ex.getMessage()), "delete without the hold says the profile is open");
        }
        check(Files.exists(heldCopy.resolve("streams.properties")), "a missing hold does not delete the profile");
        Profiles.deleteHeld(library, heldCopy, own);
        if (own != null) own.close();
        check(!Files.exists(heldCopy), "the window that holds a saved copy can delete it");
        boolean gone = true;
        for (Profiles.Entry entry : Profiles.list(library)) if ("Spare".equals(entry.name) || "Held Copy".equals(entry.name)) gone = false;
        check(gone, "a deleted profile leaves the list");
    }

    static void refused(Path library, Path dir, String message, String what) {
        try {
            Profiles.delete(library, dir);
            check(false, what);
        } catch (IOException ex) {
            check(message.equals(ex.getMessage()), what);
        }
    }

    static void renameFileOnly(Path library, Path city) throws IOException {
        Profiles.rename(library, city, "City Metro");
        check(Files.isDirectory(city) && "city".equals(city.getFileName().toString()), "rename leaves the folder in place");
        check("City Metro".equals(load(city.resolve("settings.properties")).getProperty(Profiles.NAME_KEY)), "rename writes the new name");
        Profiles.rename(library, city, "City");
        check("City".equals(load(city.resolve("settings.properties")).getProperty(Profiles.NAME_KEY)), "the name can be put back");
    }

    static Properties load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); }
        return p;
    }

    static void store(Path dir, Properties p) throws IOException {
        Files.createDirectories(dir);
        try (Writer w = Files.newBufferedWriter(dir.resolve("settings.properties"), StandardCharsets.UTF_8)) { p.store(w, "test"); }
    }

    static String text(Path file) throws IOException { return Files.readString(file, StandardCharsets.UTF_8); }

    static boolean same(Path a, Path b) {
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    static void deleteTree(Path root) {
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}
    }
}
