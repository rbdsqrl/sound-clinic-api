package com.simplehearing.analytics.service;

import com.simplehearing.analytics.dto.CaseSummaryResponse;
import com.simplehearing.analytics.dto.CaseTrendResponse;
import com.simplehearing.analytics.dto.MemberSummaryResponse;
import com.simplehearing.analytics.dto.ScheduleResponse;
import com.simplehearing.analytics.dto.TimeSeriesResponse.Bucket;
import com.simplehearing.analytics.enums.Granularity;
import com.simplehearing.common.exception.ApiException;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xddf.usermodel.chart.AxisPosition;
import org.apache.poi.xddf.usermodel.chart.BarDirection;
import org.apache.poi.xddf.usermodel.chart.ChartTypes;
import org.apache.poi.xddf.usermodel.chart.XDDFBarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFCategoryAxis;
import org.apache.poi.xddf.usermodel.chart.XDDFChart;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory;
import org.apache.poi.xddf.usermodel.chart.XDDFNumericalDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFValueAxis;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Builds the multi-sheet Excel workbook behind the Analytics screen's "Export Excel" button:
 * every child, every therapist and every session in the chosen window, plus native charts.
 * Reuses {@link AnalyticsService}'s queries so the numbers always match what the screen shows.
 */
@Service
public class AnalyticsExportService {

    /** Keeps the in-memory workbook small enough for the 512MB host. */
    static final int MAX_EXPORT_DAYS = 366;

    private final AnalyticsService analytics;

    public AnalyticsExportService(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    public byte[] export(UUID orgId, LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Both 'from' and 'to' are required");
        }
        if (to.isBefore(from)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "'to' must not be before 'from'");
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_EXPORT_DAYS) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Export window too wide — choose at most 12 months");
        }

        Granularity granularity = ChronoUnit.DAYS.between(from, to) > 90 ? Granularity.MONTHLY : Granularity.WEEKLY;

        List<CaseSummaryResponse> cases = analytics.cases(orgId, from, to);
        List<MemberSummaryResponse> members = analytics.members(orgId, from, to);
        List<CaseTrendResponse> trends = analytics.casesTrends(orgId, granularity, from, to, null);
        List<ScheduleResponse.Entry> sessions = analytics.schedule(orgId, from, to, null, null, null).sessions();
        if (sessions == null) sessions = List.of();

        Map<UUID, String> childNames = new LinkedHashMap<>();
        for (CaseSummaryResponse c : cases) childNames.put(c.patientId(), c.patientName());

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles st = new Styles(wb);
            // Create sheets up front so the Summary can sit first yet chart the later sheets.
            XSSFSheet summary = wb.createSheet("Summary");
            XSSFSheet therapistSheet = wb.createSheet("Therapists");
            XSSFSheet childSheet = wb.createSheet("Children");
            XSSFSheet pairSheet = wb.createSheet("Therapist x Child");
            XSSFSheet trendSheet = wb.createSheet("Progress Trend");
            XSSFSheet sessionSheet = wb.createSheet("Sessions");

            Tally therapistTally = new Tally();
            Tally childTally = new Tally();
            Map<String, Tally> pairTally = new TreeMap<>();
            Map<String, java.util.Set<String>> therapistsByChild = new LinkedHashMap<>();
            for (ScheduleResponse.Entry e : sessions) {
                String t = nz(e.therapistName());
                String c = nz(e.patientName());
                therapistTally.add(t, e.status());
                childTally.add(c, e.status());
                pairTally.computeIfAbsent(t + "\u0000" + c, k -> new Tally()).add("", e.status());
                therapistsByChild.computeIfAbsent(c, k -> new java.util.TreeSet<>()).add(t);
            }

            writeTherapists(therapistSheet, st, members, therapistTally);
            Map<UUID, double[]> trendAvg = writeProgressTrend(trendSheet, st, trends, childNames, granularity);
            writeChildren(childSheet, st, cases, childTally, therapistsByChild, trendAvg);
            writePairs(pairSheet, st, pairTally);
            writeSessions(sessionSheet, st, sessions);
            writeSummary(summary, st, from, to, cases, members, sessions, therapistSheet, members.size());

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not build the Excel export");
        }
    }

    // ── Sheets ──────────────────────────────────────────────────────────────────

    private void writeSummary(XSSFSheet sh, Styles st, LocalDate from, LocalDate to,
                              List<CaseSummaryResponse> cases, List<MemberSummaryResponse> members,
                              List<ScheduleResponse.Entry> sessions, XSSFSheet therapistSheet, int therapistCount) {
        long completed = sessions.stream().filter(s -> "COMPLETED".equals(s.status())).count();
        long noShow = sessions.stream().filter(s -> "NO_SHOW".equals(s.status())).count();
        long cancelled = sessions.stream().filter(s -> isCancelled(s.status())).count();
        long held = completed + noShow + cancelled;

        Row title = sh.createRow(0);
        text(title, 0, "Analytics export", st.title);
        text(sh.createRow(1), 0, "Period: " + from + " to " + to, null);

        String[][] kpis = {
                {"Children", String.valueOf(cases.size())},
                {"Therapists / members", String.valueOf(members.size())},
                {"Total sessions in period", String.valueOf(sessions.size())},
                {"Sessions completed", String.valueOf(completed)},
                {"Sessions cancelled", String.valueOf(cancelled)},
                {"No-shows", String.valueOf(noShow)},
                {"Attendance %", held == 0 ? "-" : Math.round(completed * 100.0 / held) + "%"},
        };
        int r = 3;
        for (String[] k : kpis) {
            Row row = sh.createRow(r++);
            text(row, 0, k[0], st.bold);
            text(row, 1, k[1], null);
        }
        sh.setColumnWidth(0, 30 * 256);
        sh.setColumnWidth(1, 16 * 256);

        if (therapistCount > 0) {
            // Therapists sheet: A=name, D=completed, E=cancelled (see writeTherapists).
            barChart(sh, therapistSheet, "Sessions per therapist", 3, 0, therapistCount,
                    new int[]{3, 4}, new String[]{"Completed", "Cancelled"}, 3, 12, 13, 32);
        }
    }

    private void writeTherapists(XSSFSheet sh, Styles st, List<MemberSummaryResponse> members, Tally tally) {
        header(sh, st, "Therapist", "Role", "Cases assigned", "Sessions completed", "Sessions cancelled",
                "No-shows", "Activities created", "Activities assigned", "IEP plans");
        int r = 1;
        for (MemberSummaryResponse m : members) {
            Counts c = tally.get(nz(m.therapistName()));
            Row row = sh.createRow(r++);
            text(row, 0, m.therapistName(), null);
            text(row, 1, m.role(), null);
            num(row, 2, m.casesAssigned());
            num(row, 3, c.completed);
            num(row, 4, c.cancelled);
            num(row, 5, c.noShow);
            num(row, 6, m.activitiesCreated());
            num(row, 7, m.activitiesAssigned());
            num(row, 8, m.iepPlans());
        }
        widths(sh, 9, 26);
    }

    private void writeChildren(XSSFSheet sh, Styles st, List<CaseSummaryResponse> cases, Tally tally,
                               Map<String, java.util.Set<String>> therapistsByChild, Map<UUID, double[]> trendAvg) {
        header(sh, st, "Child", "Therapist(s)", "Sessions attended", "Sessions upcoming", "Sessions cancelled",
                "No-shows", "Attendance %", "Therapies", "Activities assigned", "Long-term goals",
                "Avg session score", "Avg goal mastery %", "Payment status");
        int r = 1;
        for (CaseSummaryResponse c : cases) {
            Counts k = tally.get(nz(c.patientName()));
            int held = k.completed + k.noShow + k.cancelled;
            double[] avg = trendAvg.get(c.patientId());
            Row row = sh.createRow(r++);
            text(row, 0, c.patientName(), null);
            text(row, 1, String.join(", ", therapistsByChild.getOrDefault(nz(c.patientName()), java.util.Set.of())), null);
            num(row, 2, c.sessionsAttended());
            num(row, 3, c.sessionsUpcoming());
            num(row, 4, c.sessionsCancelled());
            num(row, 5, k.noShow);
            if (held > 0) num(row, 6, Math.round(k.completed * 1000.0 / held) / 10.0);
            num(row, 7, c.therapyCount());
            num(row, 8, c.activitiesAssigned());
            num(row, 9, c.ltGoals());
            if (avg != null && !Double.isNaN(avg[0])) num(row, 10, round1(avg[0]));
            if (avg != null && !Double.isNaN(avg[1])) num(row, 11, round1(avg[1]));
            text(row, 12, c.paymentStatus(), null);
        }
        widths(sh, 13, 22);
        sh.setColumnWidth(1, 36 * 256);
    }

    private void writePairs(XSSFSheet sh, Styles st, Map<String, Tally> pairs) {
        header(sh, st, "Therapist", "Child", "Sessions completed", "Sessions cancelled", "No-shows",
                "Total sessions", "Attendance %");
        int r = 1;
        for (Map.Entry<String, Tally> e : pairs.entrySet()) {
            String[] parts = e.getKey().split("\u0000", -1);
            Counts c = e.getValue().get("");
            int held = c.completed + c.cancelled + c.noShow;
            Row row = sh.createRow(r++);
            text(row, 0, parts[0], null);
            text(row, 1, parts.length > 1 ? parts[1] : "", null);
            num(row, 2, c.completed);
            num(row, 3, c.cancelled);
            num(row, 4, c.noShow);
            num(row, 5, c.total);
            if (held > 0) num(row, 6, Math.round(c.completed * 1000.0 / held) / 10.0);
        }
        widths(sh, 7, 24);
    }

    /**
     * One row per child per period, then an all-children average table with a line chart.
     * Returns each child's whole-window average score and mastery for the Children sheet.
     */
    private Map<UUID, double[]> writeProgressTrend(XSSFSheet sh, Styles st, List<CaseTrendResponse> trends,
                                                   Map<UUID, String> names, Granularity g) {
        header(sh, st, "Child", "Period", "Sessions completed", "Cancelled", "No-shows",
                "Avg session score", "Goal mastery %", "Attendance %");
        Map<UUID, double[]> perChild = new LinkedHashMap<>();
        Map<LocalDate, double[]> perPeriod = new TreeMap<>(); // sum score, n score, sum mastery, n mastery
        Map<LocalDate, String> labels = new TreeMap<>();
        int r = 1;
        for (CaseTrendResponse t : trends) {
            String name = names.getOrDefault(t.patientId(), "");
            double sumScore = 0, sumMastery = 0; int nScore = 0, nMastery = 0;
            for (Bucket b : t.buckets()) {
                int held = b.sessionsCompleted() + b.sessionsNoShow() + b.sessionsCancelled();
                Row row = sh.createRow(r++);
                text(row, 0, name, null);
                text(row, 1, b.label() != null ? b.label() : String.valueOf(b.periodStart()), null);
                num(row, 2, b.sessionsCompleted());
                num(row, 3, b.sessionsCancelled());
                num(row, 4, b.sessionsNoShow());
                if (b.avgPerformanceScore() != null) num(row, 5, round1(b.avgPerformanceScore()));
                if (b.masteryPct() != null) num(row, 6, round1(b.masteryPct()));
                if (held > 0) num(row, 7, Math.round(b.sessionsCompleted() * 1000.0 / held) / 10.0);

                double[] p = perPeriod.computeIfAbsent(b.periodStart(), k -> new double[4]);
                labels.putIfAbsent(b.periodStart(), b.label() != null ? b.label() : String.valueOf(b.periodStart()));
                if (b.avgPerformanceScore() != null) { sumScore += b.avgPerformanceScore(); nScore++; p[0] += b.avgPerformanceScore(); p[1]++; }
                if (b.masteryPct() != null) { sumMastery += b.masteryPct(); nMastery++; p[2] += b.masteryPct(); p[3]++; }
            }
            perChild.put(t.patientId(), new double[]{
                    nScore > 0 ? sumScore / nScore : Double.NaN,
                    nMastery > 0 ? sumMastery / nMastery : Double.NaN});
        }
        widths(sh, 8, 20);

        // Averages-across-children table to the right, charted below it.
        int col = 10;
        Row h = sh.getRow(0);
        text(h, col, "Period (" + g.name().toLowerCase() + ")", st.header);
        text(h, col + 1, "Avg session score (all children)", st.header);
        text(h, col + 2, "Avg goal mastery % (all children)", st.header);
        int pr = 1;
        for (Map.Entry<LocalDate, double[]> e : perPeriod.entrySet()) {
            Row row = sh.getRow(pr) != null ? sh.getRow(pr) : sh.createRow(pr);
            pr++;
            text(row, col, labels.get(e.getKey()), null);
            double[] v = e.getValue();
            if (v[1] > 0) num(row, col + 1, round1(v[0] / v[1])); else num(row, col + 1, 0);
            if (v[3] > 0) num(row, col + 2, round1(v[2] / v[3])); else num(row, col + 2, 0);
        }
        sh.setColumnWidth(col, 22 * 256);
        sh.setColumnWidth(col + 1, 30 * 256);
        sh.setColumnWidth(col + 2, 32 * 256);
        if (!perPeriod.isEmpty()) {
            lineChart(sh, "Average score and goal mastery over time", col, 1, perPeriod.size(),
                    new int[]{col + 1, col + 2}, new String[]{"Avg session score", "Avg goal mastery %"},
                    col, pr + 2, col + 8, pr + 22);
        }
        return perChild;
    }

    private void writeSessions(XSSFSheet sh, Styles st, List<ScheduleResponse.Entry> sessions) {
        header(sh, st, "Date", "Start time", "Duration (min)", "Child", "Therapist", "Program", "Status", "Cost");
        List<ScheduleResponse.Entry> sorted = new ArrayList<>(sessions);
        sorted.sort(Comparator.comparing(ScheduleResponse.Entry::sessionDate,
                Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(e -> nz(e.startTime())));
        int r = 1;
        for (ScheduleResponse.Entry e : sorted) {
            Row row = sh.createRow(r++);
            if (e.sessionDate() != null) {
                Cell c = row.createCell(0);
                c.setCellValue(e.sessionDate());
                c.setCellStyle(st.date);
            }
            text(row, 1, e.startTime(), null);
            num(row, 2, e.durationMinutes());
            text(row, 3, e.patientName(), null);
            text(row, 4, e.therapistName(), null);
            text(row, 5, e.programName(), null);
            text(row, 6, e.status(), null);
            if (e.cost() != null) num(row, 7, e.cost().doubleValue());
        }
        widths(sh, 8, 20);
        sh.createFreezePane(0, 1);
        sh.setAutoFilter(new CellRangeAddress(0, Math.max(r - 1, 0), 0, 7));
    }

    // ── Charts ──────────────────────────────────────────────────────────────────

    /** Clustered column chart on {@code host}, reading category/value ranges from {@code data}. */
    private void barChart(XSSFSheet host, XSSFSheet data, String title, int catCol, int firstRowOffsetUnused,
                          int rows, int[] valueCols, String[] seriesNames,
                          int c1, int r1, int c2, int r2) {
        XSSFDrawing drawing = host.createDrawingPatriarch();
        XSSFClientAnchor anchor = drawing.createAnchor(0, 0, 0, 0, c1, r1, c2, r2);
        XDDFChart chart = drawing.createChart(anchor);
        chart.setTitleText(title);
        chart.setTitleOverlay(false);
        XDDFCategoryAxis bottom = chart.createCategoryAxis(AxisPosition.BOTTOM);
        XDDFValueAxis left = chart.createValueAxis(AxisPosition.LEFT);
        XDDFBarChartData bar = (XDDFBarChartData) chart.createData(ChartTypes.BAR, bottom, left);
        bar.setBarDirection(BarDirection.COL);
        // Categories are therapist names in column A of the Therapists sheet.
        XDDFDataSource<String> cats = XDDFDataSourcesFactory.fromStringCellRange(data, new CellRangeAddress(1, rows, 0, 0));
        for (int i = 0; i < valueCols.length; i++) {
            XDDFNumericalDataSource<Double> vals = XDDFDataSourcesFactory.fromNumericCellRange(
                    data, new CellRangeAddress(1, rows, valueCols[i], valueCols[i]));
            XDDFChartData.Series s = bar.addSeries(cats, vals);
            s.setTitle(seriesNames[i], null);
        }
        chart.plot(bar);
    }

    private void lineChart(XSSFSheet sh, String title, int catCol, int firstRow, int rows,
                           int[] valueCols, String[] seriesNames, int c1, int r1, int c2, int r2) {
        XSSFDrawing drawing = sh.createDrawingPatriarch();
        XSSFClientAnchor anchor = drawing.createAnchor(0, 0, 0, 0, c1, r1, c2, r2);
        XDDFChart chart = drawing.createChart(anchor);
        chart.setTitleText(title);
        chart.setTitleOverlay(false);
        XDDFCategoryAxis bottom = chart.createCategoryAxis(AxisPosition.BOTTOM);
        XDDFValueAxis left = chart.createValueAxis(AxisPosition.LEFT);
        XDDFChartData line = chart.createData(ChartTypes.LINE, bottom, left);
        XDDFDataSource<String> cats = XDDFDataSourcesFactory.fromStringCellRange(
                sh, new CellRangeAddress(firstRow, firstRow + rows - 1, catCol, catCol));
        for (int i = 0; i < valueCols.length; i++) {
            XDDFNumericalDataSource<Double> vals = XDDFDataSourcesFactory.fromNumericCellRange(
                    sh, new CellRangeAddress(firstRow, firstRow + rows - 1, valueCols[i], valueCols[i]));
            XDDFChartData.Series s = line.addSeries(cats, vals);
            s.setTitle(seriesNames[i], null);
        }
        chart.plot(line);
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private static final class Counts { int completed, cancelled, noShow, total; }

    private static final class Tally {
        private final Map<String, Counts> map = new LinkedHashMap<>();
        private static final Counts EMPTY = new Counts();

        void add(String key, String status) {
            Counts c = map.computeIfAbsent(key, k -> new Counts());
            c.total++;
            if ("COMPLETED".equals(status)) c.completed++;
            else if ("NO_SHOW".equals(status)) c.noShow++;
            else if (isCancelled(status)) c.cancelled++;
        }

        Counts get(String key) { return map.getOrDefault(key, EMPTY); }
    }

    private static final class Styles {
        final CellStyle header, title, bold, date;

        Styles(XSSFWorkbook wb) {
            Font hf = wb.createFont();
            hf.setBold(true);
            hf.setColor(IndexedColors.WHITE.getIndex());
            header = wb.createCellStyle();
            header.setFont(hf);
            header.setFillForegroundColor(IndexedColors.TEAL.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            header.setBorderBottom(BorderStyle.THIN);
            header.setWrapText(true);

            Font tf = wb.createFont();
            tf.setBold(true);
            tf.setFontHeightInPoints((short) 16);
            title = wb.createCellStyle();
            title.setFont(tf);

            Font bf = wb.createFont();
            bf.setBold(true);
            bold = wb.createCellStyle();
            bold.setFont(bf);

            date = wb.createCellStyle();
            date.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("dd mmm yyyy"));
        }
    }

    private static void header(XSSFSheet sh, Styles st, String... titles) {
        Row row = sh.createRow(0);
        for (int i = 0; i < titles.length; i++) text(row, i, titles[i], st.header);
        sh.createFreezePane(0, 1);
    }

    private static void text(Row row, int col, String value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(value == null ? "" : value);
        if (style != null) c.setCellStyle(style);
    }

    private static void num(Row row, int col, double value) {
        row.createCell(col).setCellValue(value);
    }

    private static void widths(XSSFSheet sh, int cols, int chars) {
        for (int i = 0; i < cols; i++) sh.setColumnWidth(i, chars * 256);
    }

    private static boolean isCancelled(String status) {
        return "CANCELLED".equals(status) || "CANCELLATION_REQUESTED".equals(status);
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }

    private static String nz(String s) { return s == null ? "" : s; }
}
