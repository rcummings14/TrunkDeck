package p25monitor;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumn;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Live call log: CSV export / daily history for Excel, and saved column order and widths. */
public final class CallHistoryTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) {
        try { run(); } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("CallHistoryTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static void run() throws Exception {
        Path dir = Files.createTempDirectory("td-history");
        RadioSystem s = new RadioSystem(); s.name = "Example County, North";
        Talkgroup t = new Talkgroup(); t.decimal = 2001; t.alphaTag = "FIRE \"DISPATCH\""; t.category = "Fire";
        CallEvent e = new CallEvent();
        e.protocol = "P25"; e.event = "Group Call"; e.talkgroup = 2001; e.radioId = 1234567; e.frequencyMHz = 851.0125;
        e.durationMs = 14_600; e.levelDb = -41.4; e.details = "PHASE 1";
        e.receivedAt = new GregorianCalendar(2026, Calendar.NOVEMBER, 19, 16, 22, 5).getTimeInMillis();
        String[] row = CallHistory.fields(e, t, s);
        check(row[0].equals("2026-11-19") && row[1].equals("16:22:05"), "full date and time (" + row[0] + " " + row[1] + ")");
        check(row[4].equals("2001") && row[8].equals("851.01250") && row[10].equals("14") && row[11].equals("-41"), "TG, MHz, seconds and level as in the log");
        check(row.length == 14 && row[12].isEmpty() && row[13].equals("PHASE 1"), "bit errors stay blank until measured, and details stay last");
        e.bitsPerFrame = 1.2;
        String[] measured = CallHistory.fields(e, t, s);
        check(measured[11].equals("-41") && measured[12].equals("1.2") && measured[13].equals("PHASE 1"), "a measured bit-error average is saved to one decimal (" + measured[12] + ")");
        String line = CallHistory.line(row);
        check(line.startsWith("2026-11-19,16:22:05,\"Example County, North\",P25,2001,\"FIRE \"\"DISPATCH\"\"\",Fire,"), "commas and quotes are quoted for Excel: " + line);

        CallEvent several = new CallEvent();
        several.event = "Group Call"; several.talkgroup = 2001; several.radioId = 3120;
        several.talker(3144); several.talker(3001);
        RadioSystem named = new RadioSystem(); named.name = "Named"; named.radios.setManual(3001, "DISPATCH");
        String radios = CallHistory.fields(several, t, named)[7];
        check(radios.equals("3120, 3144, " + named.radioLabel(3001)), "every radio of a call is saved, the last to talk at the end (" + radios + ")");
        check(CallHistory.fields(several, t, null)[7].equals("3120, 3144, 3001"), "radio numbers without a system");
        check(CallHistory.line(CallHistory.fields(several, t, null)).contains(",\"3120, 3144, 3001\","), "the radios stay in one CSV cell");
        check(CallHistory.fields(e, t, s)[7].equals(s.radioLabel(1234567)), "a call with one radio reads as before");

        CallEvent analog = new CallEvent(); analog.protocol = "Analog FM"; analog.event = "Analog Call"; analog.to = "Fire"; analog.talkgroup = -1; analog.frequencyMHz = 155.37;
        analog.receivedAt = e.receivedAt;
        String[] af = CallHistory.fields(analog, null, s);
        check(af[4].isEmpty() && af[5].equals("Fire") && af[10].isEmpty(), "an analog call leaves TG blank and is named after its channel; no length until it ends");
        ScannerDisplay glass = new ScannerDisplay();
        glass.onCall(analog, null);
        check("Fire".equals(glass.alpha) && glass.tgText.isEmpty() && glass.category.isEmpty(), "scanner shows the channel name and leaves the talkgroup line blank");
        CallEvent digital = new CallEvent(); digital.protocol = "P25"; digital.event = "Group Call"; digital.talkgroup = 2001; digital.to = "2001";
        glass.onCall(digital, null);
        check("TG 2001".equals(glass.tgText) && "TALKGROUP 2001".equals(glass.alpha), "a digital call still shows its talkgroup");
        CallEvent unit = new CallEvent(); unit.protocol = "APCO-25"; unit.event = "Unit to Unit Call"; unit.talkgroup = -1; unit.to = "12345";
        glass.onCall(unit, null);
        check("12345".equals(glass.tgText) && "12345".equals(glass.alpha), "a unit-to-unit call still shows the radio it is calling");
        CallEvent conv = new CallEvent();
        conv.protocol = "APCO-25"; conv.event = "Group Call"; conv.talkgroup = -1; conv.to = "Fire Dispatch"; conv.radioId = 4369; conv.frequencyMHz = 155.25;
        conv.receivedAt = e.receivedAt;
        glass.onCall(conv, null);
        check("Fire Dispatch".equals(glass.alpha) && glass.tgText.isEmpty() && glass.radioId == 4369, "a P25 conventional call with Show talkgroups off shows the channel name and a blank talkgroup");
        CallEvent encName = new CallEvent();
        encName.protocol = "APCO-25"; encName.event = "Encrypted Group Call"; encName.talkgroup = -1; encName.to = "Tac";
        glass.onCall(encName, null);
        check("Tac".equals(glass.alpha) && glass.tgText.isEmpty(), "an encrypted conventional call with Show talkgroups off still shows the channel name");
        String[] cf = CallHistory.fields(conv, null, s);
        check(cf[4].isEmpty() && cf[5].equals("Fire Dispatch") && cf[7].equals("4369"), "the log leaves TG blank, names the channel, and keeps the radio (" + cf[4] + " / " + cf[5] + " / " + cf[7] + ")");
        CallEvent shownTg = new CallEvent();
        shownTg.protocol = "APCO-25"; shownTg.event = "Group Call"; shownTg.talkgroup = 1; shownTg.to = "1";
        glass.onCall(shownTg, null);
        check("TG 1".equals(glass.tgText) && "TALKGROUP 1".equals(glass.alpha), "a P25 group call with a talkgroup still shows that talkgroup");

        Path out = dir.resolve("export.csv");
        CallHistory.write(out, List.of(row, CallHistory.fields(analog, null, s)));
        List<String> lines = Files.readAllLines(out, StandardCharsets.UTF_8);
        check(lines.size() == 3 && lines.get(0).startsWith("﻿Date,Time,System") && lines.get(0).endsWith("Level dB,Bit errors/frame,Details"), "export: byte-order mark, header and one row per call");
        check(!Files.exists(dir.resolve("export.csv.tmp")), "no temporary file left behind");

        Path hist = dir.resolve("call-history");
        CallHistory.appendNow(hist, row);
        CallHistory.appendNow(hist, row);
        CallHistory.append(hist, CallHistory.fields(analog, null, s), null);
        CallHistory.flush();
        Path day = hist.resolve("calls-2026-11-19.csv");
        List<String> dl = Files.readAllLines(day, StandardCharsets.UTF_8);
        check(dl.size() == 4 && dl.get(0).startsWith("﻿Date") && !dl.get(1).startsWith("﻿") && dl.stream().filter(x -> x.contains("Date,Time")).count() == 1,
                "daily history: header written once, then one line per call (" + dl.size() + " lines)");
        analog.receivedAt += 24L * 3600_000;
        CallHistory.appendNow(hist, CallHistory.fields(analog, null, s));
        check(Files.exists(hist.resolve("calls-2026-11-20.csv")), "the next day's calls go in the next day's file");

        Path oldDay = hist.resolve("calls-2026-12-12.csv");
        String oldHeader = "Date,Time,System,Protocol,TG,Alpha tag,Category,Radio,Freq MHz,Event,Secs,Level dB,Details";
        String oldRow = "2026-12-12,09:01:02,\"City, FD\",P25,101,\"FIRE \"\"DISPATCH\"\"\",Fire,1234,453.73750,Group Call,8,-40,\"PHASE 1, extra\"";
        Files.writeString(oldDay, CallHistory.BOM + oldHeader + "\r\n" + oldRow + "\r\n", StandardCharsets.UTF_8);
        CallEvent today = new CallEvent();
        today.protocol = "APCO-25"; today.event = "Group Call"; today.talkgroup = 2001; today.radioId = 7;
        today.frequencyMHz = 460.3; today.durationMs = 3000; today.levelDb = -33; today.bitsPerFrame = 1.5;
        today.details = "PHASE 1";
        today.receivedAt = new GregorianCalendar(2026, Calendar.DECEMBER, 12, 18, 5, 6).getTimeInMillis();
        CallHistory.appendNow(hist, CallHistory.fields(today, t, s));
        List<List<String>> upgraded = Csv.parse(Files.readString(oldDay, StandardCharsets.UTF_8));
        check(upgraded.size() == 3 && upgraded.get(0).get(12).equals("Bit errors/frame") && upgraded.get(0).get(13).equals("Details"),
                "an older daily file gains the bit-errors column");
        check(upgraded.get(1).get(2).equals("City, FD") && upgraded.get(1).get(5).equals("FIRE \"DISPATCH\"")
                && upgraded.get(1).get(12).isEmpty() && upgraded.get(1).get(13).equals("PHASE 1, extra"),
                "older calls keep a blank bit-errors cell before details");
        check(upgraded.get(2).get(12).equals("1.5") && upgraded.get(2).get(13).equals("PHASE 1"), "the new call stores its bit errors");
        check(!Files.exists(oldDay.resolveSibling("calls-2026-12-12.csv.tmp")), "upgrade leaves no temporary file");
        CallHistory.appendNow(hist, CallHistory.fields(today, t, s));
        upgraded = Csv.parse(Files.readString(oldDay, StandardCharsets.UTF_8));
        check(upgraded.size() == 4 && upgraded.stream().filter(r -> "Date".equals(r.get(0))).count() == 1,
                "a file that already has the column is only appended");

        Path foreign = hist.resolve("calls-2026-12-13.csv");
        Files.writeString(foreign, "Date,Time,Note\r\n2026-12-13,01:00:00,kept\r\n", StandardCharsets.UTF_8);
        CallEvent otherDay = new CallEvent();
        otherDay.event = "Group Call"; otherDay.bitsPerFrame = 2;
        otherDay.receivedAt = new GregorianCalendar(2026, Calendar.DECEMBER, 13, 2, 0, 0).getTimeInMillis();
        CallHistory.appendNow(hist, CallHistory.fields(otherDay, null, null));
        String foreignText = Files.readString(foreign, StandardCharsets.UTF_8);
        check(foreignText.startsWith("Date,Time,Note") && foreignText.contains("kept") && foreignText.contains(",2.0,"),
                "a hand-edited daily file keeps its header and still gets the new call");

        // saved column layout
        JTable table = new JTable(new DefaultTableModel(new Object[]{"A", "B", "C", "D"}, 0));
        List<TableColumn> all = new ArrayList<>();
        for (int i = 0; i < 4; i++) { all.add(table.getColumnModel().getColumn(i)); all.get(i).setPreferredWidth(50 + i); }
        int[] defW = ColumnLayout.widths(all);
        int[] cols = {0, 1, 2, 3};
        ColumnLayout.apply(table, all, cols, defW, "2:200,0:80,3:60,1:90");
        check(ColumnLayout.encode(table).equals("2:200,0:80,3:60,1:90"), "a saved order and widths come back (" + ColumnLayout.encode(table) + ")");
        ColumnLayout.apply(table, all, cols, defW, null);
        check(ColumnLayout.encode(table).equals("0:50,1:51,2:52,3:53"), "Reset columns: the usual order and widths");
        ColumnLayout.apply(table, all, cols, defW, "2:200,0:80,1:90");
        check(ColumnLayout.encode(table).equals("0:50,1:51,2:52,3:53"), "a layout saved with other columns (an older version) is not used");
        ColumnLayout.apply(table, all, new int[]{0, 2}, defW, "2:120,0:70");
        check(ColumnLayout.encode(table).equals("2:120,0:70"), "a smaller set of columns (Simple view) has its own layout");
        ColumnLayout.apply(table, all, cols, defW, "garbage,1:x");
        check(table.getColumnCount() == 4, "a damaged setting falls back to the defaults");

        Talkgroup muted = new Talkgroup(); muted.decimal = 2001; muted.muted = true;
        check(MonitorPage.hiddenFromLog(s, e, muted), "a muted talkgroup stays out of the live call log");
        Talkgroup clear = new Talkgroup(); clear.decimal = 2001;
        check(!MonitorPage.hiddenFromLog(s, e, clear), "an unmuted talkgroup stays in the live call log");
        CallEvent enc = new CallEvent(); enc.event = "Encrypted Group Call"; enc.talkgroup = 9; enc.details = "ENCRYPTED";
        check(!MonitorPage.hiddenFromLog(s, enc, null), "an encrypted call that is not muted still shows");
        s.talkgroups.add(muted);
        CallEvent later = new CallEvent(); later.event = "Group Call"; later.talkgroup = 2001; later.frequencyMHz = 851.0125;
        check(MonitorPage.hiddenFromLog(s, later, null), "a later update to a muted talkgroup stays out of the live call log");
        CallEvent emerg = new CallEvent(); emerg.event = "Emergency Group Call"; emerg.talkgroup = 2001;
        check(MonitorPage.hiddenFromLog(s, emerg, null), "an emergency on a muted talkgroup stays out of the live call log");
        Talkgroup other = new Talkgroup(); other.decimal = 42;
        CallEvent skipped = new CallEvent(); skipped.event = "Group Call"; skipped.talkgroup = 42; skipped.details = "LISTED";
        check(!MonitorPage.hiddenFromLog(s, skipped, other), "a call skipped for another reason still shows");
        s.lockout.add(Math.round(analog.frequencyMHz * 1e6));
        check(MonitorPage.hiddenFromLog(s, analog, null), "a locked-out frequency stays out of the live call log");
        CallEvent open = new CallEvent(); open.event = "Analog Call"; open.talkgroup = -1; open.frequencyMHz = 154.25; open.to = "Roads";
        check(!MonitorPage.hiddenFromLog(s, open, null), "a frequency that is not locked out still shows");
        RadioSystem dmr = new RadioSystem(); dmr.kind = RadioSystem.DMR;
        Talkgroup range = new Talkgroup(); range.decimal = 100; range.rangeEnd = 199; range.muted = true;
        dmr.talkgroups.add(range);
        CallEvent inRange = new CallEvent(); inRange.event = "Group Call"; inRange.talkgroup = 150; inRange.protocol = "DMR";
        check(MonitorPage.hiddenFromLog(dmr, inRange, null), "a DMR id inside a muted range stays out of the live call log");
        muted.muted = false;
        check(!MonitorPage.hiddenFromLog(s, e, clear), "unmuting does not by itself hide the talkgroup");
    }
}
