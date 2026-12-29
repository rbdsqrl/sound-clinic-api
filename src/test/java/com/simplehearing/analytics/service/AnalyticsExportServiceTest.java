package com.simplehearing.analytics.service;

import com.simplehearing.analytics.dto.CaseSummaryResponse;
import com.simplehearing.analytics.dto.CaseTrendResponse;
import com.simplehearing.analytics.dto.MemberSummaryResponse;
import com.simplehearing.analytics.dto.ScheduleResponse;
import com.simplehearing.analytics.dto.TimeSeriesResponse.Bucket;
import com.simplehearing.common.exception.ApiException;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class AnalyticsExportServiceTest {

    @Test
    void buildsWorkbookWithSheetsAndCharts() throws Exception {
        AnalyticsService analytics = Mockito.mock(AnalyticsService.class);
        UUID org = UUID.randomUUID(), child = UUID.randomUUID(), therapist = UUID.randomUUID();
        LocalDate from = LocalDate.of(2026, 12, 1), to = LocalDate.of(2026, 12, 28);

        Mockito.when(analytics.cases(org, from, to)).thenReturn(List.of(
                new CaseSummaryResponse(child, "Aarav", 2, 1, 1, 1, 3, 2, "PAID")));
        Mockito.when(analytics.members(org, from, to)).thenReturn(List.of(
                new MemberSummaryResponse(therapist, "Dr Rao", "THERAPIST", 1, 2, 3, 1, 1)));
        Mockito.when(analytics.casesTrends(eq(org), any(), eq(from), eq(to), any())).thenReturn(List.of(
                new CaseTrendResponse(child, List.of(
                        new Bucket(from, "1–7 Dec", 40.0, 4, 10, 2, 0, 0, 0, 2, 70.0, null, null),
                        new Bucket(from.plusDays(7), "8–14 Dec", null, 0, 0, 1, 0, 1, 0, 2, null, null, null)))));
        Mockito.when(analytics.schedule(eq(org), eq(from), eq(to), any(), any(), any())).thenReturn(
                new ScheduleResponse(2, 0.0, 0.0, 50.0, 60, 30, List.of(
                        new ScheduleResponse.Entry(UUID.randomUUID(), from, "10:00", 30, "Speech", "Aarav", "Dr Rao", "COMPLETED", BigDecimal.TEN),
                        new ScheduleResponse.Entry(UUID.randomUUID(), from.plusDays(8), "10:00", 30, "Speech", "Aarav", "Dr Rao", "CANCELLED", null))));

        byte[] bytes = new AnalyticsExportService(analytics).export(org, from, to);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertEquals(6, wb.getNumberOfSheets());
            assertEquals("Aarav", wb.getSheet("Children").getRow(1).getCell(0).getStringCellValue());
            assertEquals(50.0, wb.getSheet("Children").getRow(1).getCell(6).getNumericCellValue());
            assertEquals(2, wb.getSheet("Sessions").getLastRowNum());
            assertEquals(1, wb.getSheet("Summary").getDrawingPatriarch().getCharts().size());
            assertEquals(1, wb.getSheet("Progress Trend").getDrawingPatriarch().getCharts().size());
        }
    }

    @Test
    void rejectsWindowOverTwelveMonths() {
        AnalyticsExportService svc = new AnalyticsExportService(Mockito.mock(AnalyticsService.class));
        ApiException e = assertThrows(ApiException.class,
                () -> svc.export(UUID.randomUUID(), LocalDate.of(2025, 1, 1), LocalDate.of(2026, 12, 1)));
        assertTrue(e.getMessage().contains("12 months"));
    }
}
