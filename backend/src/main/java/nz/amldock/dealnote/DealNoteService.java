package nz.amldock.dealnote;

import nz.amldock.deal.Deal;
import nz.amldock.deal.DealFields;
import nz.amldock.deal.DealStatus;
import nz.amldock.dealnote.dto.DealNoteDto;
import nz.amldock.document.Document;
import nz.amldock.document.DocumentRepository;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.DocumentType;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The deal's notes timeline: the broker's opening note, reviewers' comments, and one entry per
 * state change, in the order they happened.
 *
 * <p>Authorisation is the caller's job. {@code DealController} resolves the deal and runs
 * {@code DealLifecycleService.assertCanRead} before anything here is invoked — a note is exactly
 * as readable as the deal it belongs to.
 */
@Service
public class DealNoteService {

    private final DealNoteRepository notes;
    private final DocumentRepository documents;
    private final UserRepository users;

    public DealNoteService(DealNoteRepository notes, DocumentRepository documents, UserRepository users) {
        this.notes = notes;
        this.documents = documents;
        this.users = users;
    }

    /** Records a state change. Called by DealService inside the transition's transaction. */
    @Transactional
    public DealNote appendTransition(Deal deal, UserPrincipal actor, String body,
                                     DealStatus from, DealStatus to) {
        // Not every verb carries a note (handover, start review, close). Those are visible in the
        // audit log; the timeline is for what people actually wrote.
        if (body == null || body.isBlank()) return null;
        return save(deal.getId(), actor.id(), body, from, to);
    }

    /** Records a free comment — no state change. */
    @Transactional
    public DealNote appendComment(Deal deal, UserPrincipal actor, String body) {
        return save(deal.getId(), actor.id(), body, null, null);
    }

    private DealNote save(Long dealId, Long authorId, String body, DealStatus from, DealStatus to) {
        DealNote n = new DealNote();
        n.setDealId(dealId);
        n.setAuthorUserId(authorId);
        n.setBody(body.trim());
        n.setStatusFrom(from);
        n.setStatusTo(to);
        return notes.save(n);
    }

    /**
     * The whole timeline, oldest first.
     *
     * <p>The opening entry is synthesised from the deal rather than read from {@code deal_note}.
     * That keeps the broker's note editable while the deal is NEW without the timeline either
     * double-posting on a re-handover or needing clearing logic that can drift from the field.
     */
    @Transactional(readOnly = true)
    public List<DealNoteDto> timeline(DealFields deal) {
        return timeline(deal, null);
    }

    /**
     * The timeline as it stood at an instant, for reading a deal version back.
     *
     * <p>Takes {@link DealFields} rather than {@link Deal} so a {@code DealVersion} can ask the
     * same question of itself: the opening entry then renders from the broker note the version
     * froze, not from whatever the live deal says now.
     *
     * <p>{@code deal_note} is append-only and never edited or deleted, so cutting it at a point in
     * time is exact — which is why versions do not copy it.
     *
     * @param upTo latest entry to include, or null for the whole thread
     */
    @Transactional(readOnly = true)
    public List<DealNoteDto> timeline(DealFields deal, Instant upTo) {
        List<DealNote> rows = notes.findAllByDealIdOrderByCreatedAtAsc(deal.getDealId());
        List<Document> recordings = voiceRecordings(deal.getDealId());

        List<Long> authorIds = new ArrayList<>(rows.stream().map(DealNote::getAuthorUserId).distinct().toList());
        if (!authorIds.contains(deal.getCreatedByUserId())) authorIds.add(deal.getCreatedByUserId());
        recordings.stream().map(Document::getUploadedByUserId)
                .filter(id -> id != null && !authorIds.contains(id))
                .distinct()
                .forEach(authorIds::add);
        Map<Long, User> byId = users.findAllById(authorIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        List<DealNoteDto> out = new ArrayList<>();

        // The broker's typed note opens the thread, attributed to whoever created the deal and
        // timestamped when they did. Recordings are their own entries below, not part of this one.
        if (deal.getNotes() != null && !deal.getNotes().isBlank()) {
            User author = byId.get(deal.getCreatedByUserId());
            out.add(new DealNoteDto(
                    null, DealNoteDto.CREATION,
                    deal.getCreatedByUserId(),
                    author == null ? null : author.getFullName(),
                    author == null ? null : author.getEmail(),
                    deal.getNotes(),
                    null, null,
                    null,
                    deal.getCreatedAt()));
        }

        // Each recording is a note in its own right, stamped with when it was uploaded rather than
        // folded into the opening entry. They are kept out of the Documents panel for the same
        // reason: they are things the agent said, not evidence on file.
        recordings.forEach(d -> {
            User a = d.getUploadedByUserId() == null ? null : byId.get(d.getUploadedByUserId());
            out.add(new DealNoteDto(
                    null, DealNoteDto.VOICE,
                    d.getUploadedByUserId(),
                    a == null ? null : a.getFullName(),
                    a == null ? null : a.getEmail(),
                    d.getDocumentType() == DocumentType.VOICE_NOTE_PURPOSE ? "Transaction purpose" : null,
                    null, null,
                    d.getId(),
                    d.getCreatedAt()));
        });

        rows.forEach(n -> {
            User a = byId.get(n.getAuthorUserId());
            out.add(new DealNoteDto(
                    n.getId(),
                    n.getStatusTo() == null ? DealNoteDto.COMMENT : DealNoteDto.TRANSITION,
                    n.getAuthorUserId(),
                    a == null ? null : a.getFullName(),
                    a == null ? null : a.getEmail(),
                    n.getBody(),
                    n.getStatusFrom(), n.getStatusTo(),
                    null,
                    n.getCreatedAt()));
        });

        // The opening entry carries the deal's creation timestamp, and a note written seconds
        // later can round to the same instant, so sort explicitly rather than trusting insertion
        // order to hold.
        out.sort(Comparator.comparing(DealNoteDto::createdAt));
        // Filtered after the sort rather than in the queries above, so the one rule covers the
        // synthesised opening entry as well as the rows — and that entry carries the deal's
        // creation time, which is not something the deal_note query could have excluded.
        if (upTo == null) return out;
        return out.stream().filter(n -> !n.createdAt().isAfter(upTo)).toList();
    }

    /**
     * The agent's recordings on this deal, live ones only: VOICE_NOTE (the review-step note) and
     * VOICE_NOTE_PURPOSE (the answer to the transaction-purpose question).
     */
    private List<Document> voiceRecordings(Long dealId) {
        return documents.findAllByDealIdAndStatusOrderByCreatedAtDesc(dealId, DocumentStatus.ACTIVE)
                .stream()
                .filter(d -> d.getDocumentType() == DocumentType.VOICE_NOTE
                        || d.getDocumentType() == DocumentType.VOICE_NOTE_PURPOSE)
                .toList();
    }
}
