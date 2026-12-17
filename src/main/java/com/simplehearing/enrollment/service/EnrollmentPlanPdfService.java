package com.simplehearing.enrollment.service;

import com.lowagie.text.*;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.simplehearing.activity.entity.Activity;
import com.simplehearing.activity.entity.ActivityAssignment;
import com.simplehearing.activity.entity.ActivityInstruction;
import com.simplehearing.activity.enums.AssignmentStatus;
import com.simplehearing.activity.repository.ActivityAssignmentRepository;
import com.simplehearing.activity.repository.ActivityInstructionRepository;
import com.simplehearing.activity.repository.ActivityRepository;
import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.common.exception.ResourceNotFoundException;
import com.simplehearing.enrollment.entity.Enrollment;
import com.simplehearing.enrollment.repository.EnrollmentRepository;
import com.simplehearing.iep.entity.IEPGoal;
import com.simplehearing.iep.entity.IEPPlan;
import com.simplehearing.iep.repository.IEPGoalRepository;
import com.simplehearing.iep.repository.IEPPlanRepository;
import com.simplehearing.patient.entity.Patient;
import com.simplehearing.patient.repository.PatientParentRepository;
import com.simplehearing.patient.repository.PatientRepository;
import com.simplehearing.program.repository.ProgramRepository;
import com.simplehearing.subscription.repository.SubscriptionRepository;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.enums.Role;
import com.simplehearing.user.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A simple printable plan for one therapy: the schedule and therapist, the IEP goals and the home activities
 * assigned to it. Built fresh from live data on every call — nothing is stored.
 */
@Service
public class EnrollmentPlanPdfService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("d MMM yyyy");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("h:mm a");

    private static final Font TITLE_FONT = new Font(Font.HELVETICA, 20, Font.BOLD);
    private static final Font HEADING_FONT = new Font(Font.HELVETICA, 13, Font.BOLD, new Color(0x37, 0x41, 0x51));
    private static final Font BODY_FONT = new Font(Font.HELVETICA, 10, Font.NORMAL);
    private static final Font BOLD_FONT = new Font(Font.HELVETICA, 10, Font.BOLD);
    private static final Font MUTED_FONT = new Font(Font.HELVETICA, 9, Font.ITALIC, Color.GRAY);
    private static final Font TABLE_HEADER_FONT = new Font(Font.HELVETICA, 9, Font.BOLD, Color.WHITE);
    private static final Color ACCENT = new Color(0x63, 0x66, 0xf1);

    private final EnrollmentRepository enrollmentRepository;
    private final PatientRepository patientRepository;
    private final PatientParentRepository patientParentRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final ProgramRepository programRepository;
    private final UserRepository userRepository;
    private final IEPPlanRepository iepPlanRepository;
    private final IEPGoalRepository iepGoalRepository;
    private final ActivityAssignmentRepository assignmentRepository;
    private final ActivityRepository activityRepository;
    private final ActivityInstructionRepository instructionRepository;

    public EnrollmentPlanPdfService(EnrollmentRepository enrollmentRepository, PatientRepository patientRepository,
                                    PatientParentRepository patientParentRepository,
                                    SubscriptionRepository subscriptionRepository, ProgramRepository programRepository,
                                    UserRepository userRepository, IEPPlanRepository iepPlanRepository,
                                    IEPGoalRepository iepGoalRepository,
                                    ActivityAssignmentRepository assignmentRepository,
                                    ActivityRepository activityRepository,
                                    ActivityInstructionRepository instructionRepository) {
        this.enrollmentRepository = enrollmentRepository;
        this.patientRepository = patientRepository;
        this.patientParentRepository = patientParentRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.programRepository = programRepository;
        this.userRepository = userRepository;
        this.iepPlanRepository = iepPlanRepository;
        this.iepGoalRepository = iepGoalRepository;
        this.assignmentRepository = assignmentRepository;
        this.activityRepository = activityRepository;
        this.instructionRepository = instructionRepository;
    }

    @Transactional(readOnly = true)
    public PlanPdf generate(UUID enrollmentId, UserPrincipal principal) {
        Enrollment e = enrollmentRepository.findById(enrollmentId)
                .filter(x -> x.getOrgId().equals(principal.getOrgId()))
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));
        // Same visibility as the patient profile: staff see every case, a parent only their own child's.
        if (principal.getUser().hasRole(Role.PARENT)) {
            boolean linked = patientParentRepository.findById_PatientId(e.getPatientId()).stream()
                    .anyMatch(pp -> pp.getId().getParentId().equals(principal.getId()));
            if (!linked) throw new ApiException(HttpStatus.FORBIDDEN, "You are not linked to this patient");
        }
        Patient patient = patientRepository.findByIdAndOrgId(e.getPatientId(), principal.getOrgId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient not found"));
        String patientName = (patient.getFirstName() + " " + (patient.getLastName() == null ? "" : patient.getLastName())).trim();
        String programName = subscriptionRepository.findById(e.getSubscriptionId())
                .flatMap(s -> programRepository.findById(s.getProgramId()))
                .map(p -> p.getName()).orElse("Therapy");
        String therapist = userRepository.findById(e.getTherapistId())
                .map(u -> (u.getFirstName() + " " + u.getLastName()).trim()).orElse("—");

        List<IEPPlan> plans = iepPlanRepository.findByEnrollmentId(e.getId());
        Map<UUID, List<IEPGoal>> goalsByPlan = plans.isEmpty() ? Map.of()
                : iepGoalRepository.findByPlanIdIn(plans.stream().map(IEPPlan::getId).toList()).stream()
                .collect(Collectors.groupingBy(IEPGoal::getPlanId));

        List<ActivityAssignment> assignments = assignmentRepository
                .findByOrgIdAndPatientIdOrderByCreatedAtDesc(principal.getOrgId(), e.getPatientId()).stream()
                .filter(a -> e.getId().equals(a.getEnrollmentId()))
                .filter(a -> a.getStatus() != AssignmentStatus.DISCONTINUED)
                .toList();
        Map<UUID, Activity> activities = activityRepository
                .findAllById(assignments.stream().map(ActivityAssignment::getActivityId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Activity::getId, a -> a));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 48, 48, 56, 56);
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();

            doc.add(new Paragraph("Therapy Plan", TITLE_FONT));
            doc.add(new Paragraph(patientName + "  ·  " + programName, HEADING_FONT));
            doc.add(spacer(4));
            doc.add(new Paragraph("Generated " + LocalDate.now().format(DATE_FMT), MUTED_FONT));
            doc.add(spacer(14));

            // ── Therapy ──
            doc.add(new Paragraph("Therapy", HEADING_FONT));
            doc.add(spacer(6));
            PdfPTable info = new PdfPTable(2);
            info.setWidthPercentage(100);
            info.setWidths(new float[]{1f, 3f});
            addRow(info, "Program", programName);
            addRow(info, "Therapist", therapist);
            addRow(info, "Dates", fmt(e.getStartDate()) + (e.getEndDate() != null ? " – " + fmt(e.getEndDate()) : ""));
            addRow(info, "Session", e.getSessionDurationMinutes() + " minutes"
                    + (e.getStartTime() != null ? " at " + e.getStartTime().format(TIME_FMT) : ""));
            addRow(info, "Days", daysOf(e));
            addRow(info, "Status", humanise(e.getStatus().name()));
            doc.add(info);
            doc.add(spacer(16));

            // ── IEP ──
            doc.add(new Paragraph("Individual Education Plan", HEADING_FONT));
            doc.add(spacer(6));
            List<IEPGoal> allGoals = plans.stream().flatMap(p -> goalsByPlan.getOrDefault(p.getId(), List.of()).stream()).toList();
            if (plans.isEmpty()) {
                doc.add(new Paragraph("No IEP is linked to this therapy yet.", MUTED_FONT));
            }
            for (IEPPlan plan : plans) {
                doc.add(new Paragraph(plan.getTitle() + (plan.getStartDate() != null
                        ? "  (" + fmt(plan.getStartDate()) + (plan.getEndDate() != null ? " – " + fmt(plan.getEndDate()) : "") + ")" : ""), BOLD_FONT));
                doc.add(spacer(4));
                List<IEPGoal> goals = goalsByPlan.getOrDefault(plan.getId(), List.of());
                if (goals.isEmpty()) {
                    doc.add(new Paragraph("No goals added.", MUTED_FONT));
                } else {
                    PdfPTable t = new PdfPTable(4);
                    t.setWidthPercentage(100);
                    t.setWidths(new float[]{2.4f, 1.3f, 1.6f, 1f});
                    header(t, "Goal"); header(t, "Domain"); header(t, "Target"); header(t, "Status");
                    for (IEPGoal g : goals) {
                        Phrase goal = new Phrase(g.getTitle(), BOLD_FONT);
                        if (g.getGoalStatement() != null && !g.getGoalStatement().isBlank()) {
                            goal.add(new Chunk("\n" + g.getGoalStatement(), BODY_FONT));
                        }
                        PdfPCellHelper.add(t, goal);
                        t.addCell(cell(g.getDomain() == null ? "—"
                                : g.getCustomDomain() != null && !g.getCustomDomain().isBlank() ? g.getCustomDomain() : humanise(g.getDomain().name())));
                        t.addCell(cell((g.getTargetCriteria() == null || g.getTargetCriteria().isBlank() ? "—" : g.getTargetCriteria())
                                + (g.getTargetDate() != null ? "\nby " + fmt(g.getTargetDate()) : "")));
                        t.addCell(cell(humanise(g.getStatus().name())));
                    }
                    doc.add(t);
                }
                doc.add(spacer(8));
            }
            if (!plans.isEmpty() && allGoals.isEmpty()) doc.add(spacer(2));
            doc.add(spacer(8));

            // ── Home activities ──
            doc.add(new Paragraph("Home activities", HEADING_FONT));
            doc.add(spacer(6));
            if (assignments.isEmpty()) {
                doc.add(new Paragraph("No home activities are assigned to this therapy yet.", MUTED_FONT));
            } else {
                for (ActivityAssignment a : assignments) {
                    Activity act = activities.get(a.getActivityId());
                    String title = act == null ? "Activity" : act.getTitle();
                    doc.add(new Paragraph(title, BOLD_FONT));
                    doc.add(new Paragraph(humanise(a.getStatus().name())
                            + (a.getStartDate() != null ? "  ·  from " + fmt(a.getStartDate()) : "")
                            + (a.getDueDate() != null ? "  ·  until " + fmt(a.getDueDate()) : ""), MUTED_FONT));
                    List<ActivityInstruction> steps = instructionRepository.findByActivityIdOrderByOrderIndexAsc(a.getActivityId());
                    int n = 1;
                    for (ActivityInstruction s : steps) {
                        Paragraph p = new Paragraph(n++ + ".  " + s.getText(), BODY_FONT);
                        p.setIndentationLeft(12);
                        doc.add(p);
                    }
                    if (act != null && act.getTipsAndSuggestions() != null && !act.getTipsAndSuggestions().isBlank()) {
                        Paragraph tip = new Paragraph("Tip: " + act.getTipsAndSuggestions(), MUTED_FONT);
                        tip.setIndentationLeft(12);
                        doc.add(tip);
                    }
                    doc.add(spacer(8));
                }
            }
            doc.close();
        } catch (DocumentException ex) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to build the plan PDF");
        }
        String filename = "therapy-plan-" + patientName.toLowerCase().replaceAll("[^a-z0-9]+", "-") + ".pdf";
        return new PlanPdf(out.toByteArray(), filename);
    }

    public record PlanPdf(byte[] bytes, String filename) {}

    private static String daysOf(Enrollment e) {
        Set<DayOfWeek> days = e.getSessionDays();
        if (days == null || days.isEmpty()) return e.getDayOfWeek() != null ? dayName(e.getDayOfWeek()) : "—";
        return days.stream().sorted().map(EnrollmentPlanPdfService::dayName).collect(Collectors.joining(", "));
    }

    private static String dayName(DayOfWeek d) { return d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH); }

    private static String fmt(LocalDate d) { return d == null ? "—" : d.format(DATE_FMT); }

    private static String humanise(String enumName) {
        String s = enumName.replace('_', ' ').toLowerCase();
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static Paragraph spacer(float h) {
        Paragraph p = new Paragraph(" ");
        p.setLeading(h);
        return p;
    }

    private static void addRow(PdfPTable t, String label, String value) {
        t.addCell(cell(label, BOLD_FONT));
        t.addCell(cell(value, BODY_FONT));
    }

    private static void header(PdfPTable t, String text) {
        com.lowagie.text.pdf.PdfPCell c = new com.lowagie.text.pdf.PdfPCell(new Phrase(text, TABLE_HEADER_FONT));
        c.setBackgroundColor(ACCENT);
        c.setPadding(5);
        t.addCell(c);
    }

    private static com.lowagie.text.pdf.PdfPCell cell(String text) { return cell(text, BODY_FONT); }

    private static com.lowagie.text.pdf.PdfPCell cell(String text, Font font) {
        com.lowagie.text.pdf.PdfPCell c = new com.lowagie.text.pdf.PdfPCell(new Phrase(text == null ? "—" : text, font));
        c.setPadding(5);
        c.setBorderColor(new Color(0xe5, 0xe7, 0xeb));
        return c;
    }

    /** Adds a pre-built phrase as a padded, bordered cell. */
    private static final class PdfPCellHelper {
        static void add(PdfPTable t, Phrase p) {
            com.lowagie.text.pdf.PdfPCell c = new com.lowagie.text.pdf.PdfPCell(p);
            c.setPadding(5);
            c.setBorderColor(new Color(0xe5, 0xe7, 0xeb));
            t.addCell(c);
        }
    }
}
