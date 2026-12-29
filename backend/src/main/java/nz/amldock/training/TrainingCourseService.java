package nz.amldock.training;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.dto.DownloadUrlResponse;
import nz.amldock.document.dto.UploadUrlResponse;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.training.dto.AnswerFeedbackDto;
import nz.amldock.training.dto.CheckAnswerRequest;
import nz.amldock.training.dto.CourseAttemptResultDto;
import nz.amldock.training.dto.CreateTrainingCourseRequest;
import nz.amldock.training.dto.SubmitCourseAttemptRequest;
import nz.amldock.training.dto.TrainingAttendeeDto;
import nz.amldock.training.dto.TrainingCourseDto;
import nz.amldock.training.dto.TrainingCourseFileDto;
import nz.amldock.training.dto.TrainingCourseFileUploadUrlRequest;
import nz.amldock.training.dto.TrainingCourseOptionDto;
import nz.amldock.training.dto.TrainingCourseQuestionDto;
import nz.amldock.training.dto.UpdateTrainingCourseRequest;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.FirmMembershipRepository;
import nz.amldock.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Training courses: material plus a questionnaire, assigned to branch staff.
 *
 * The list endpoint is role-aware exactly like {@link TrainingSessionService} — managers see
 * every course in the selected scope, staff see only their own assignments, only their own
 * roster row, and never the answer key.
 *
 * <p>A course with no reporting entity is AMLDOCK training, set by the platform administrator
 * in the platform console: everyone who takes training is enrolled automatically
 * ({@link PlatformTrainingEnrolment}), every entity's register lists it beside its own courses
 * — with the roster narrowed to that entity's people — and only the platform administrator may
 * change it.
 */
@Service
public class TrainingCourseService {

    private static final String ENTITY_TYPE = "TrainingCourse";

    private final TrainingCourseRepository courses;
    private final TrainingCourseFileRepository files;
    private final TrainingCourseQuestionRepository questions;
    private final TrainingCourseQuestionOptionRepository options;
    private final TrainingCourseAssigneeRepository assignees;
    private final UserRepository users;
    private final FirmMembershipRepository memberships;
    private final FirmBranchRepository branches;
    private final ScopeStatusGuard scope;
    private final FileStorageService storage;
    private final AuditService audit;
    private final TrainingNotifier notifier;
    private final PlatformTrainingEnrolment enrolment;
    private final long maxBytes;
    private final Duration uploadTtl;
    private final Duration downloadTtl;

    public TrainingCourseService(TrainingCourseRepository courses,
                                 TrainingCourseFileRepository files,
                                 TrainingCourseQuestionRepository questions,
                                 TrainingCourseQuestionOptionRepository options,
                                 TrainingCourseAssigneeRepository assignees,
                                 UserRepository users,
                                 FirmMembershipRepository memberships,
                                 FirmBranchRepository branches,
                                 ScopeStatusGuard scope,
                                 FileStorageService storage,
                                 AuditService audit,
                                 TrainingNotifier notifier,
                                 PlatformTrainingEnrolment enrolment,
                                 @Value("${S3_MAX_BYTES:26214400}") long maxBytes,
                                 @Value("${S3_UPLOAD_TTL_MINUTES:5}") long uploadTtlMinutes,
                                 @Value("${S3_DOWNLOAD_TTL_MINUTES:5}") long downloadTtlMinutes) {
        this.courses = courses;
        this.files = files;
        this.questions = questions;
        this.options = options;
        this.assignees = assignees;
        this.users = users;
        this.memberships = memberships;
        this.branches = branches;
        this.scope = scope;
        this.storage = storage;
        this.audit = audit;
        this.notifier = notifier;
        this.enrolment = enrolment;
        this.maxBytes = maxBytes;
        this.uploadTtl = Duration.ofMinutes(uploadTtlMinutes);
        this.downloadTtl = Duration.ofMinutes(downloadTtlMinutes);
    }

    /**
     * Training managers get the scope's whole catalogue; everyone else gets their assignments.
     *
     * {@code mine} forces the personal view whatever the caller's role — see
     * {@link TrainingSessionService#list}. It matters more here than for sessions: it is also
     * what keeps the answer key out of the payload for a compliance officer who has been
     * assigned a course themselves.
     */
    @Transactional(readOnly = true)
    public List<TrainingCourseDto> list(Long requestedFirmId, Long branchId, boolean mine) {
        UserPrincipal actor = TrainingScope.currentPrincipal();
        // Includes AUDIT: an auditor reviewing whether the assessments are adequate needs the
        // questions and their answer key, and can never sit a course — assertAssignable admits
        // only branch- and firm-level staff, so there is no integrity concern in showing it.
        boolean privileged = TrainingSessionService.canViewWholeRegister(actor.role()) && !mine;

        List<TrainingCourse> rows;
        Set<Long> platformRoster = null;
        if (privileged) {
            Long firmId = TrainingScope.resolveTargetFirm(actor, requestedFirmId);
            // An auditor is held to their session's branch, whatever was asked for.
            Long resolvedBranch = resolveBranch(actor.pinBranch(branchId), firmId);
            rows = courses.findAllScoped(firmId, resolvedBranch);
            if (firmId != null) {
                // An entity's register also lists AMLDOCK training, which its people take too —
                // showing only those people's rows. With no firm (the platform console) the
                // AMLDOCK courses are the whole list, with everyone on them.
                rows = mergeInOrder(rows, courses.findAllScoped(null, null));
                platformRoster = TrainingScope.membersInScope(memberships, firmId, resolvedBranch);
            }
        } else {
            // Keyed on the caller's own id, so this can only ever return courses they are on.
            Set<Long> assigned = assignees.findAllByUserId(actor.id()).stream()
                    .map(TrainingCourseAssignee::getTrainingCourseId)
                    .collect(Collectors.toSet());
            rows = assigned.isEmpty() ? List.of() : courses.findAllByIdInOrdered(assigned);
        }
        return toDtos(rows, actor, privileged, platformRoster);
    }

    /** Soonest due first, undated last, newest first among equals — the repository's own order. */
    private static final Comparator<TrainingCourse> REGISTER_ORDER = Comparator
            .comparing((TrainingCourse c) -> c.getDueDate() == null ? 1 : 0)
            .thenComparing(TrainingCourse::getDueDate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(TrainingCourse::getId, Comparator.reverseOrder());

    private static List<TrainingCourse> mergeInOrder(List<TrainingCourse> a, List<TrainingCourse> b) {
        List<TrainingCourse> all = new ArrayList<>(a);
        all.addAll(b);
        all.sort(REGISTER_ORDER);
        return all;
    }

    @Transactional
    public TrainingCourseDto create(CreateTrainingCourseRequest req) {
        UserPrincipal actor = TrainingScope.currentPrincipal();
        Long firmId = TrainingScope.resolveTargetFirm(actor, req.realEstateFirmId());
        Long branchId = resolveBranch(req.firmBranchId(), firmId);
        scope.assertWritable(firmId, branchId);
        validateQuestions(req.questions());

        TrainingCourse c = new TrainingCourse();
        c.setName(req.name().trim());
        c.setDescription(trimToNull(req.description()));
        c.setDueDate(req.dueDate());
        c.setPassMarkPercent(req.passMarkPercent());
        c.setRealEstateFirmId(firmId);
        c.setFirmBranchId(branchId);
        c.setCreatedByUserId(actor.id());
        TrainingCourse saved = courses.save(c);

        replaceQuestions(saved, req.questions());
        List<Long> newlyAssigned;
        if (TrainingScope.isPlatform(firmId)) {
            // AMLDOCK training has no roster to pick: it is everyone's, in every entity, and
            // stays so as people join. Nobody is emailed — it appears in My Training.
            newlyAssigned = enrolment.enrolEveryoneInCourse(saved.getId());
        } else {
            // A brand-new course has no existing roster, so everyone added is newly assigned.
            newlyAssigned = replaceRoster(saved, req.assigneeUserIds());
            notifyNewlyAssigned(saved, newlyAssigned);
        }

        audit.record(AuditAction.TRAINING_COURSE_CREATED, ENTITY_TYPE, saved.getId(),
                "Created " + (TrainingScope.isPlatform(firmId) ? "AMLDOCK course " : "course ")
                        + saved.getName() + " for " + newlyAssigned.size() + " staff");
        return toDtos(List.of(saved), actor, true, null).get(0);
    }

    @Transactional
    public TrainingCourseDto update(Long id, UpdateTrainingCourseRequest req) {
        TrainingCourse c = mustLoad(id);
        UserPrincipal actor = TrainingScope.currentPrincipal();
        TrainingScope.assertMayChange(actor, c.getRealEstateFirmId(), "course");
        scope.assertWritable(c.getRealEstateFirmId(), c.getFirmBranchId());

        if (req.name() != null && !req.name().isBlank()) c.setName(req.name().trim());
        if (req.description() != null) c.setDescription(trimToNull(req.description()));
        if (req.passMarkPercent() != null) c.setPassMarkPercent(req.passMarkPercent());
        // dueDate is replace-semantics, not "null means leave alone": the due date is optional
        // and clearing it is a real edit, which the usual null check would silently swallow.
        c.setDueDate(req.dueDate());

        // A supplied questionnaire or roster replaces the old one; omitting it changes nothing.
        if (req.questions() != null) {
            validateQuestions(req.questions());
            replaceQuestions(c, req.questions());
        }
        // Only the people this adds get an email — anyone already on the course is left alone.
        // AMLDOCK training has no roster to edit: it is everyone's.
        if (req.assigneeUserIds() != null && !TrainingScope.isPlatform(c.getRealEstateFirmId())) {
            notifyNewlyAssigned(c, replaceRoster(c, req.assigneeUserIds()));
        }

        audit.record(AuditAction.TRAINING_COURSE_UPDATED, ENTITY_TYPE, c.getId(),
                "Updated course " + c.getName());
        return toDtos(List.of(c), actor, true, null).get(0);
    }

    /** Deletes are gated by Role.canDeleteRecords() — and by @PreAuthorize on the controller. */
    @Transactional
    public void delete(Long id) {
        TrainingCourse c = mustLoad(id);
        scope.assertWritable(c.getRealEstateFirmId(), c.getFirmBranchId());
        UserPrincipal actor = TrainingScope.currentPrincipal();
        if (!actor.role().canDeleteRecords()) {
            throw new ForbiddenException(
                    "Only ROOT, a senior manager or a compliance officer may delete a course");
        }
        if (actor.role() != Role.ROOT) {
            TrainingScope.assertMayChange(actor, c.getRealEstateFirmId(), "course");
        }

        // Take the S3 objects out first — the rows are about to stop pointing at them.
        for (TrainingCourseFile f : files.findAllByTrainingCourseIdOrderByIdAsc(c.getId())) {
            if (f.getS3Key() != null) storage.delete(f.getS3Key());
        }
        // Children cascade in the DB; clear them here so the JPA context agrees.
        clearQuestions(c.getId());
        files.deleteAllByTrainingCourseId(c.getId());
        assignees.deleteAllByTrainingCourseId(c.getId());
        courses.delete(c);

        audit.record(AuditAction.TRAINING_COURSE_DELETED, ENTITY_TYPE, id,
                "Deleted course " + c.getName());
    }

    /* ---------- sitting the assessment ---------- */

    /**
     * Score one attempt. The client only ever sends which options it picked — it never receives
     * the answer key (see {@link #toDtos}) — so the marking happens here and nowhere else.
     *
     * Retakes are unlimited; the row holds the latest attempt. A pass is never un-set, so
     * someone who passed and later retook out of interest stays done.
     */
    @Transactional
    public CourseAttemptResultDto submitAttempt(Long courseId, SubmitCourseAttemptRequest req) {
        TrainingCourse c = mustLoad(courseId);
        UserPrincipal actor = TrainingScope.currentPrincipal();
        TrainingScope.assertMayTake(actor, c.getRealEstateFirmId(), "course");
        scope.assertWritable(c.getRealEstateFirmId(), c.getFirmBranchId());

        TrainingCourseAssignee row = assignees
                .findByTrainingCourseIdAndUserId(c.getId(), actor.id())
                .orElseThrow(() -> new ForbiddenException("You are not assigned to this course"));

        List<TrainingCourseQuestion> qs = questions.findAllByTrainingCourseIdOrderByPositionAsc(c.getId());
        int total = qs.size();
        int correct;

        if (total == 0) {
            // Material-only course: there is nothing to mark, so reading it is the completion.
            correct = 0;
        } else {
            Map<Long, Set<Long>> submitted = new HashMap<>();
            for (SubmitCourseAttemptRequest.AnswerInput a : (req.answers() == null ? List.<SubmitCourseAttemptRequest.AnswerInput>of() : req.answers())) {
                if (a == null || a.questionId() == null) continue;
                submitted.put(a.questionId(), a.selectedOptionIds() == null
                        ? Set.of()
                        : a.selectedOptionIds().stream().filter(Objects::nonNull).collect(Collectors.toSet()));
            }

            Map<Long, List<TrainingCourseQuestionOption>> optionsByQuestion = options
                    .findAllByQuestionIdInOrderByPositionAsc(qs.stream().map(TrainingCourseQuestion::getId).toList())
                    .stream().collect(Collectors.groupingBy(TrainingCourseQuestionOption::getQuestionId));

            int scored = 0;
            for (TrainingCourseQuestion q : qs) {
                if (isAnswerCorrect(optionsByQuestion.getOrDefault(q.getId(), List.of()),
                        submitted.get(q.getId()))) {
                    scored++;
                }
            }
            correct = scored;
        }

        int scorePercent = total == 0 ? 100 : (int) Math.round(correct * 100.0 / total);
        boolean passed = scorePercent >= c.getPassMarkPercent();

        row.setScorePercent(scorePercent);
        row.setPassed(passed);
        row.setAttemptCount(row.getAttemptCount() + 1);
        row.setLastAttemptAt(Instant.now());
        if (passed && row.getCompletedAt() == null) {
            row.setCompletedAt(Instant.now());
            audit.record(AuditAction.TRAINING_COURSE_COMPLETED, ENTITY_TYPE, c.getId(),
                    actor.email() + " passed " + c.getName() + " with " + scorePercent + "%");
        }
        audit.record(AuditAction.TRAINING_COURSE_ATTEMPTED, ENTITY_TYPE, c.getId(),
                actor.email() + " scored " + scorePercent + "% on " + c.getName()
                        + " (attempt " + row.getAttemptCount() + ")");

        return new CourseAttemptResultDto(scorePercent, passed, c.getPassMarkPercent(),
                correct, total, row.getAttemptCount(), row.getCompletedAt());
    }

    /**
     * Mark one question as the taker works through it, and hand back the right answer.
     *
     * This is the only path that gives up part of the key, and only for a question the caller has
     * already answered — {@link #toDtos} still nulls every {@code correct} flag, so the browser
     * cannot know an answer before committing to it. The player locks a question once checked;
     * the score still comes from {@link #submitAttempt}, which re-marks everything server-side and
     * is not told what feedback was shown.
     *
     * Read-only: checking an answer is not an attempt and touches no counter.
     */
    @Transactional(readOnly = true)
    public AnswerFeedbackDto checkAnswer(Long courseId, Long questionId, CheckAnswerRequest req) {
        TrainingCourse c = mustLoad(courseId);
        UserPrincipal actor = TrainingScope.currentPrincipal();
        TrainingScope.assertMayTake(actor, c.getRealEstateFirmId(), "course");

        // Same gate as sitting the assessment: only the people it was assigned to.
        assignees.findByTrainingCourseIdAndUserId(c.getId(), actor.id())
                .orElseThrow(() -> new ForbiddenException("You are not assigned to this course"));

        TrainingCourseQuestion q = questions.findById(questionId)
                .orElseThrow(() -> new BadRequestException("Question " + questionId + " not found"));
        if (!c.getId().equals(q.getTrainingCourseId())) {
            throw new BadRequestException("That question does not belong to this course");
        }

        List<TrainingCourseQuestionOption> opts = options
                .findAllByQuestionIdInOrderByPositionAsc(List.of(q.getId()));

        return new AnswerFeedbackDto(
                isAnswerCorrect(opts, req == null ? null : req.selectedOptionIds()),
                opts.stream().filter(TrainingCourseQuestionOption::isCorrect)
                        .map(TrainingCourseQuestionOption::getId).toList());
    }

    /**
     * The one marking rule, shared by the per-question check and the final score so they can
     * never disagree.
     *
     * Ids that don't belong to this question are dropped, so a stray or foreign option can't
     * manufacture a mark. Then set equality: a multi-choice answer has to be exactly right, with
     * no partial credit, which is what keeps the pass mark meaningful over a handful of questions.
     */
    private static boolean isAnswerCorrect(List<TrainingCourseQuestionOption> opts,
                                           Collection<Long> submitted) {
        Set<Long> valid = opts.stream()
                .map(TrainingCourseQuestionOption::getId).collect(Collectors.toSet());
        Set<Long> expected = opts.stream().filter(TrainingCourseQuestionOption::isCorrect)
                .map(TrainingCourseQuestionOption::getId).collect(Collectors.toSet());

        Set<Long> picked = submitted == null ? new HashSet<>()
                : submitted.stream().filter(Objects::nonNull).collect(Collectors.toCollection(HashSet::new));
        picked.retainAll(valid);
        return picked.equals(expected);
    }

    /* ---------- content files ---------- */

    /**
     * Presign a piece of course material.
     *
     * Deliberately no content-type guard: slides, spreadsheets, images and video are all
     * legitimate training material. Only the size cap applies, matching
     * {@link nz.amldock.document.DocumentService}.
     */
    @Transactional
    public UploadUrlResponse presignUpload(Long courseId, TrainingCourseFileUploadUrlRequest req) {
        if (req.sizeBytes() > maxBytes) {
            throw new BadRequestException("File exceeds " + (maxBytes / 1024 / 1024) + " MB limit");
        }
        TrainingCourse c = mustLoad(courseId);
        UserPrincipal actor = TrainingScope.currentPrincipal();
        TrainingScope.assertMayChange(actor, c.getRealEstateFirmId(), "course");
        scope.assertWritable(c.getRealEstateFirmId(), c.getFirmBranchId());

        TrainingCourseFile f = new TrainingCourseFile();
        f.setTrainingCourseId(c.getId());
        f.setOriginalFilename(req.filename());
        f.setContentType(req.contentType());
        f.setSizeBytes(req.sizeBytes());
        f.setDocumentStatus(DocumentStatus.PENDING);
        f.setUploadedByUserId(actor.id());
        f.setS3Key(buildKey(c.getRealEstateFirmId(), c.getId(), req.filename()));
        TrainingCourseFile saved = files.save(f);

        String url = storage.presignIncomingUpload(saved.getS3Key(), req.contentType(), req.sizeBytes(), uploadTtl);
        return new UploadUrlResponse(saved.getId(), saved.getS3Key(), url,
                req.contentType(), (int) uploadTtl.toSeconds());
    }

    @Transactional
    public TrainingCourseFileDto confirmUpload(Long courseId, Long fileId) {
        TrainingCourse c = mustLoad(courseId);
        UserPrincipal actor = TrainingScope.currentPrincipal();
        TrainingScope.assertMayChange(actor, c.getRealEstateFirmId(), "course");
        scope.assertWritable(c.getRealEstateFirmId(), c.getFirmBranchId());
        TrainingCourseFile f = mustLoadFile(courseId, fileId);

        if (f.getDocumentStatus() == DocumentStatus.ACTIVE) {
            return toFileDto(f); // idempotent
        }
        // Moves the bytes off the key the presigned URL writes to, so that URL can no longer
        // change what was confirmed (F7).
        long actualSize = storage.promoteUpload(f.getS3Key()).orElseThrow(
                () -> new BadRequestException("Object not found in S3 yet — was the upload successful?"));
        if (f.getSizeBytes() == null || actualSize != f.getSizeBytes()) {
            f.setSizeBytes(actualSize);
        }
        f.setDocumentStatus(DocumentStatus.ACTIVE);

        audit.record(AuditAction.DOCUMENT_UPLOADED, ENTITY_TYPE, c.getId(),
                "Attached " + f.getOriginalFilename() + " to course " + c.getName());
        return toFileDto(f);
    }

    // Not readOnly — writes a DOCUMENT_DOWNLOADED audit row.
    @Transactional
    public DownloadUrlResponse presignDownload(Long courseId, Long fileId) {
        UserPrincipal actor = TrainingScope.currentPrincipal();
        TrainingCourse c = courses.findById(courseId).orElse(null);
        TrainingCourseFile f = mustLoadReadableFile(c, courseId, fileId, actor);

        if (f.getDocumentStatus() != DocumentStatus.ACTIVE || f.getS3Key() == null) {
            throw new NotFoundException("That file has not finished uploading");
        }
        String url = storage.presignDownload(f.getS3Key(), f.getOriginalFilename(), downloadTtl);
        audit.record(AuditAction.DOCUMENT_DOWNLOADED, ENTITY_TYPE, c.getId(),
                "Download URL issued for " + f.getOriginalFilename());
        return new DownloadUrlResponse(url, (int) downloadTtl.toSeconds());
    }

    /** Removing material you attached is authoring, so the compliance officer may do it too. */
    @Transactional
    public void deleteFile(Long courseId, Long fileId) {
        TrainingCourse c = mustLoad(courseId);
        UserPrincipal actor = TrainingScope.currentPrincipal();
        TrainingScope.assertMayChange(actor, c.getRealEstateFirmId(), "course");
        scope.assertWritable(c.getRealEstateFirmId(), c.getFirmBranchId());
        TrainingCourseFile f = mustLoadFile(courseId, fileId);

        if (f.getS3Key() != null) storage.delete(f.getS3Key());
        files.delete(f);
        audit.record(AuditAction.DOCUMENT_DELETED, ENTITY_TYPE, c.getId(),
                "Removed " + f.getOriginalFilename() + " from course " + c.getName());
    }

    /* ---------- helpers ---------- */

    private TrainingCourse mustLoad(Long id) {
        return courses.findById(id)
                .orElseThrow(() -> new NotFoundException("Course " + id + " not found"));
    }

    /**
     * A course file the actor may read: training managers and the auditor (the whole register,
     * as in {@link #list}) or someone assigned to the course. Everyone else, and every id that
     * doesn't resolve (no course, another firm's course, no file, a file from another course),
     * gets the same 404 with the same message. Ids are sequential, and different answers would
     * map out which pairs exist (security scan F8).
     *
     * <p>AMLDOCK courses belong to no firm and are listed in every entity's register, so the firm
     * test passes for them; who may read is then the same question as for any course.
     */
    private TrainingCourseFile mustLoadReadableFile(TrainingCourse c, Long courseId, Long fileId,
                                                    UserPrincipal actor) {
        NotFoundException notFound = new NotFoundException("File not found");
        if (c == null) throw notFound;
        boolean sameFirm = actor.role().seesAllFirms()
                || TrainingScope.isPlatform(c.getRealEstateFirmId())
                || Objects.equals(actor.realEstateFirmId(), c.getRealEstateFirmId());
        if (!sameFirm || !actor.reachesBranch(c.getFirmBranchId())) throw notFound;
        boolean mayRead = TrainingSessionService.canViewWholeRegister(actor.role())
                || assignees.findByTrainingCourseIdAndUserId(c.getId(), actor.id()).isPresent();
        if (!mayRead) throw notFound;
        TrainingCourseFile f = files.findById(fileId).orElse(null);
        if (f == null || !courseId.equals(f.getTrainingCourseId())) throw notFound;
        return f;
    }

    private TrainingCourseFile mustLoadFile(Long courseId, Long fileId) {
        TrainingCourseFile f = files.findById(fileId)
                .orElseThrow(() -> new NotFoundException("File " + fileId + " not found"));
        if (!f.getTrainingCourseId().equals(courseId)) {
            throw new NotFoundException("File " + fileId + " does not belong to course " + courseId);
        }
        return f;
    }

    /**
     * The questionnaire rules. Both kinds of question are auto-scorable, which only holds if
     * every question actually has an answer key.
     */
    private static void validateQuestions(List<CreateTrainingCourseRequest.QuestionInput> input) {
        if (input == null || input.isEmpty()) return;
        int n = 0;
        for (CreateTrainingCourseRequest.QuestionInput q : input) {
            n++;
            if (q == null || q.prompt() == null || q.prompt().isBlank()) {
                throw new BadRequestException("Question " + n + " needs a prompt");
            }
            List<CreateTrainingCourseRequest.OptionInput> opts = q.options() == null ? List.of() : q.options();
            if (opts.size() < 2) {
                throw new BadRequestException("Question " + n + " needs at least two options");
            }
            if (opts.stream().anyMatch((o) -> o.label() == null || o.label().isBlank())) {
                throw new BadRequestException("Question " + n + " has an empty option");
            }
            long correct = opts.stream().filter(CreateTrainingCourseRequest.OptionInput::correct).count();
            if (q.questionType() == QuestionType.SINGLE_CHOICE && correct != 1) {
                throw new BadRequestException(
                        "Question " + n + " is single-choice and needs exactly one correct option");
            }
            if (q.questionType() == QuestionType.MULTI_CHOICE && correct < 1) {
                throw new BadRequestException(
                        "Question " + n + " needs at least one correct option");
            }
        }
    }

    /** Replace the whole questionnaire. Positions come from list order, so gaps are impossible. */
    private void replaceQuestions(TrainingCourse course,
                                  List<CreateTrainingCourseRequest.QuestionInput> input) {
        clearQuestions(course.getId());
        if (input == null || input.isEmpty()) return;

        int position = 0;
        for (CreateTrainingCourseRequest.QuestionInput qi : input) {
            TrainingCourseQuestion q = new TrainingCourseQuestion();
            q.setTrainingCourseId(course.getId());
            q.setPosition(position++);
            q.setQuestionType(qi.questionType());
            q.setPrompt(qi.prompt().trim());
            TrainingCourseQuestion savedQuestion = questions.save(q);

            int optionPosition = 0;
            List<TrainingCourseQuestionOption> batch = new ArrayList<>();
            for (CreateTrainingCourseRequest.OptionInput oi : qi.options()) {
                TrainingCourseQuestionOption o = new TrainingCourseQuestionOption();
                o.setQuestionId(savedQuestion.getId());
                o.setPosition(optionPosition++);
                o.setLabel(oi.label().trim());
                o.setCorrect(oi.correct());
                batch.add(o);
            }
            options.saveAll(batch);
        }
    }

    private void clearQuestions(Long courseId) {
        List<Long> questionIds = questions.findAllByTrainingCourseIdOrderByPositionAsc(courseId)
                .stream().map(TrainingCourseQuestion::getId).toList();
        if (!questionIds.isEmpty()) options.deleteAllByQuestionIdIn(questionIds);
        questions.deleteAllByTrainingCourseId(courseId);
        // Derived deletes are queued until the next flush, but an IDENTITY insert runs at once —
        // without this, replaceQuestions' new position-0 row reaches the DB before the old one is
        // gone and trips uq_tcq_course_position.
        questions.flush();
    }

    /**
     * Replace the roster, preserving completion for anyone who stays assigned. The eligibility
     * rule lives in {@link TrainingScope#assertAssignable} so courses and sessions can't drift.
     */
    private List<Long> replaceRoster(TrainingCourse course, List<Long> requestedUserIds) {
        Set<Long> wanted = requestedUserIds == null
                ? Set.of()
                : new LinkedHashSet<>(requestedUserIds.stream().filter(Objects::nonNull).toList());

        TrainingScope.assertAssignable(users, memberships, course.getRealEstateFirmId(),
                course.getFirmBranchId(), wanted);

        List<TrainingCourseAssignee> existing = assignees.findAllByTrainingCourseId(course.getId());
        Set<Long> existingIds = existing.stream()
                .map(TrainingCourseAssignee::getUserId).collect(Collectors.toSet());

        List<TrainingCourseAssignee> removed = existing.stream()
                .filter((a) -> !wanted.contains(a.getUserId())).toList();
        if (!removed.isEmpty()) assignees.deleteAll(removed);

        List<TrainingCourseAssignee> added = new ArrayList<>();
        for (Long userId : wanted) {
            if (existingIds.contains(userId)) continue;
            TrainingCourseAssignee a = new TrainingCourseAssignee();
            a.setTrainingCourseId(course.getId());
            a.setUserId(userId);
            added.add(a);
        }
        if (!added.isEmpty()) assignees.saveAll(added);

        // The newly-inserted user ids, which is exactly who should be emailed: on create that's
        // everyone, and on edit it's only the people who weren't already on the roster.
        return added.stream().map(TrainingCourseAssignee::getUserId).toList();
    }

    /**
     * Email the people just added to this course — after the transaction commits.
     *
     * The send is @Async, so dispatching inline would let mail escape a rollback and tell staff
     * about a course that no longer exists. Recipients and the question count are resolved here,
     * while the persistence context is still open.
     */
    private void notifyNewlyAssigned(TrainingCourse course, List<Long> newUserIds) {
        if (newUserIds.isEmpty()) return;
        List<User> recipients = users.findAllById(newUserIds);
        if (recipients.isEmpty()) return;
        int questionCount = questions.findAllByTrainingCourseIdOrderByPositionAsc(course.getId()).size();

        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            notifier.notifyCourseAssigned(course, questionCount, recipients);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                notifier.notifyCourseAssigned(course, questionCount, recipients);
            }
        });
    }

    /** A branch tag must belong to the target firm; null means firm-wide. */
    private Long resolveBranch(Long branchId, Long firmId) {
        if (branchId == null) return null;
        if (firmId == null) throw new BadRequestException("A branch requires a firm");
        FirmBranch branch = branches.findById(branchId)
                .orElseThrow(() -> new BadRequestException("Branch " + branchId + " not found"));
        if (!firmId.equals(branch.getRealEstateFirmId())) {
            throw new BadRequestException("Branch does not belong to this firm");
        }
        return branch.getId();
    }

    private TrainingCourseFileDto toFileDto(TrainingCourseFile f) {
        String email = users.findById(f.getUploadedByUserId()).map(User::getEmail).orElse(null);
        return TrainingCourseFileDto.from(f, email);
    }

    /**
     * Assemble DTOs for a page of courses with a fixed number of queries — one each for files,
     * questions, options, rosters, users and branches.
     *
     * @param platformRoster on an AMLDOCK course, whose roster is everyone on the platform, the
     *                       people this view may see — an entity's register passes its own people.
     *                       Null shows the whole roster, which only the platform administrator's
     *                       views do.
     */
    private List<TrainingCourseDto> toDtos(List<TrainingCourse> rows, UserPrincipal actor,
                                           boolean privileged, Set<Long> platformRoster) {
        if (rows.isEmpty()) return List.of();

        List<Long> courseIds = rows.stream().map(TrainingCourse::getId).toList();

        Map<Long, List<TrainingCourseFile>> filesByCourse = files
                .findAllByTrainingCourseIdInAndDocumentStatus(courseIds, DocumentStatus.ACTIVE).stream()
                .collect(Collectors.groupingBy(TrainingCourseFile::getTrainingCourseId));

        List<TrainingCourseQuestion> allQuestions =
                questions.findAllByTrainingCourseIdInOrderByPositionAsc(courseIds);
        Map<Long, List<TrainingCourseQuestion>> questionsByCourse = allQuestions.stream()
                .collect(Collectors.groupingBy(TrainingCourseQuestion::getTrainingCourseId));
        List<Long> questionIds = allQuestions.stream().map(TrainingCourseQuestion::getId).toList();
        Map<Long, List<TrainingCourseQuestionOption>> optionsByQuestion = questionIds.isEmpty()
                ? Map.of()
                : options.findAllByQuestionIdInOrderByPositionAsc(questionIds).stream()
                        .collect(Collectors.groupingBy(TrainingCourseQuestionOption::getQuestionId));

        Map<Long, List<TrainingCourseAssignee>> rosters = new HashMap<>(assignees
                .findAllByTrainingCourseIdIn(courseIds).stream()
                .collect(Collectors.groupingBy(TrainingCourseAssignee::getTrainingCourseId)));
        // An AMLDOCK course's roster is everyone on the platform. An entity's view keeps only its
        // own people, counts included; the personal view keeps only the caller's own row, so its
        // counts are theirs too rather than a figure for the whole platform.
        for (TrainingCourse c : rows) {
            if (!TrainingScope.isPlatform(c.getRealEstateFirmId())) continue;
            List<TrainingCourseAssignee> all = rosters.getOrDefault(c.getId(), List.of());
            List<TrainingCourseAssignee> kept = !privileged
                    ? all.stream().filter(a -> a.getUserId().equals(actor.id())).toList()
                    : platformRoster == null ? all
                    : all.stream().filter(a -> platformRoster.contains(a.getUserId())).toList();
            rosters.put(c.getId(), kept);
        }

        Set<Long> userIds = new HashSet<>();
        rosters.values().forEach((list) -> list.forEach((a) -> userIds.add(a.getUserId())));
        filesByCourse.values().forEach((list) -> list.forEach((f) -> userIds.add(f.getUploadedByUserId())));
        rows.forEach((c) -> userIds.add(c.getCreatedByUserId()));
        Map<Long, User> userById = userIds.isEmpty() ? Map.of()
                : users.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, Function.identity()));

        Set<Long> branchIds = rows.stream()
                .map(TrainingCourse::getFirmBranchId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, FirmBranch> branchById = branchIds.isEmpty() ? Map.of()
                : branches.findAllById(branchIds).stream()
                        .collect(Collectors.toMap(FirmBranch::getId, Function.identity()));

        List<TrainingCourseDto> out = new ArrayList<>(rows.size());
        for (TrainingCourse c : rows) {
            List<TrainingCourseAssignee> roster = rosters.getOrDefault(c.getId(), List.of());
            int assigned = roster.size();
            int completed = (int) roster.stream().filter((a) -> a.getCompletedAt() != null).count();

            Optional<TrainingCourseAssignee> mine = roster.stream()
                    .filter((a) -> a.getUserId().equals(actor.id())).findFirst();

            // Staff see only their own row — the roster is a manager's view.
            List<TrainingCourseAssignee> visible = privileged ? roster : mine.map(List::of).orElse(List.of());
            List<TrainingAttendeeDto> assigneeDtos = visible.stream()
                    .map((a) -> {
                        User u = userById.get(a.getUserId());
                        return new TrainingAttendeeDto(a.getUserId(),
                                u == null ? null : u.getFullName(),
                                u == null ? null : u.getEmail(),
                                u == null ? null : u.getRole(),
                                a.getCompletedAt(), a.getScorePercent(), a.getPassed());
                    })
                    .sorted(Comparator.comparing(
                            (TrainingAttendeeDto d) -> d.fullName() == null ? "" : d.fullName(),
                            String.CASE_INSENSITIVE_ORDER))
                    .toList();

            List<TrainingCourseFileDto> fileDtos = filesByCourse.getOrDefault(c.getId(), List.of())
                    .stream()
                    .map((f) -> {
                        User u = userById.get(f.getUploadedByUserId());
                        return TrainingCourseFileDto.from(f, u == null ? null : u.getEmail());
                    })
                    .toList();

            // The answer key goes to whoever may see it: a training manager of the course's own
            // entity, or the auditor. An AMLDOCK course is sat by the entity's managers too, so
            // its key stays with the platform administrator (and the auditor, who never sits one).
            boolean showKey = privileged && (!TrainingScope.isPlatform(c.getRealEstateFirmId())
                    || actor.role().seesAllFirms() || actor.role().isReadOnly());
            List<TrainingCourseQuestionDto> questionDtos =
                    questionsByCourse.getOrDefault(c.getId(), List.of()).stream()
                            .map((q) -> new TrainingCourseQuestionDto(
                                    q.getId(), q.getPosition(), q.getQuestionType(), q.getPrompt(),
                                    optionsByQuestion.getOrDefault(q.getId(), List.of()).stream()
                                            .map((o) -> new TrainingCourseOptionDto(
                                                    o.getId(), o.getPosition(), o.getLabel(),
                                                    // The answer key never leaves the building
                                                    // for anyone who might be sitting the course —
                                                    // including a compliance officer, whose own
                                                    // My Training request asks for mine=true.
                                                    showKey ? o.isCorrect() : null))
                                            .toList()))
                            .toList();

            FirmBranch b = c.getFirmBranchId() == null ? null : branchById.get(c.getFirmBranchId());
            User creator = userById.get(c.getCreatedByUserId());

            out.add(TrainingCourseDto.from(c,
                    b == null ? null : b.getName(),
                    creator == null ? null : creator.getEmail(),
                    fileDtos, questionDtos, assigneeDtos, assigned, completed,
                    mine.isPresent(),
                    mine.map(TrainingCourseAssignee::getCompletedAt).orElse(null),
                    mine.map(TrainingCourseAssignee::getScorePercent).orElse(null),
                    mine.map(TrainingCourseAssignee::getPassed).orElse(null),
                    mine.map(TrainingCourseAssignee::getAttemptCount).orElse(0)));
        }
        return out;
    }

    private String buildKey(Long firmId, Long courseId, String filename) {
        String sanitised = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        String scope = firmId == null ? "platform" : "firms/" + firmId;
        return "training-courses/" + scope + "/" + courseId + "/" + UUID.randomUUID() + "-" + sanitised;
    }

    private static String trimToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
