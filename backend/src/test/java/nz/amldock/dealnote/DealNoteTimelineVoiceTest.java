package nz.amldock.dealnote;

import nz.amldock.deal.Deal;
import nz.amldock.dealnote.dto.DealNoteDto;
import nz.amldock.document.Document;
import nz.amldock.document.DocumentRepository;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.DocumentType;
import nz.amldock.user.User;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Agent recordings are notes in their own right: one VOICE entry each, attributed to the uploader
 * and stamped with the upload time, rather than folded into the deal's opening entry.
 */
@ExtendWith(MockitoExtension.class)
class DealNoteTimelineVoiceTest {

    static final long DEAL_ID = 7L;
    static final long AGENT_ID = 11L;
    static final Instant CREATED = Instant.parse("2026-12-01T09:00:00Z");
    static final Instant PURPOSE_AT = Instant.parse("2026-12-01T09:05:00Z");
    static final Instant NOTE_AT = Instant.parse("2026-12-01T09:20:00Z");

    @Mock DealNoteRepository notes;
    @Mock DocumentRepository documents;
    @Mock UserRepository users;

    DealNoteService service;
    Deal deal;

    @BeforeEach
    void setUp() {
        service = new DealNoteService(notes, documents, users);

        deal = mock(Deal.class);
        lenient().when(deal.getDealId()).thenReturn(DEAL_ID);
        lenient().when(deal.getCreatedByUserId()).thenReturn(AGENT_ID);
        lenient().when(deal.getNotes()).thenReturn("Vendor wants a quick settlement.");
        lenient().when(deal.getCreatedAt()).thenReturn(CREATED);

        User agent = mock(User.class);
        lenient().when(agent.getId()).thenReturn(AGENT_ID);
        lenient().when(agent.getFullName()).thenReturn("Agent One");
        lenient().when(agent.getEmail()).thenReturn("agent@example.test");
        lenient().when(users.findAllById(anyIterable())).thenReturn(List.of(agent));

        when(notes.findAllByDealIdOrderByCreatedAtAsc(DEAL_ID)).thenReturn(List.of());
        List<Document> onFile = List.of(
                doc(3L, DocumentType.VOICE_NOTE, NOTE_AT),
                doc(2L, DocumentType.TITLE_DOC, NOTE_AT),
                doc(1L, DocumentType.VOICE_NOTE_PURPOSE, PURPOSE_AT));
        when(documents.findAllByDealIdAndStatusOrderByCreatedAtDesc(DEAL_ID, DocumentStatus.ACTIVE))
                .thenReturn(onFile);
    }

    @Test
    void eachRecordingIsItsOwnTimedEntry() {
        List<DealNoteDto> out = service.timeline(deal);

        assertThat(out).extracting(DealNoteDto::kind)
                .containsExactly(DealNoteDto.CREATION, DealNoteDto.VOICE, DealNoteDto.VOICE);

        DealNoteDto opening = out.get(0);
        assertThat(opening.voiceDocumentId()).isNull();

        DealNoteDto purpose = out.get(1);
        assertThat(purpose.voiceDocumentId()).isEqualTo(1L);
        assertThat(purpose.createdAt()).isEqualTo(PURPOSE_AT);
        assertThat(purpose.body()).isEqualTo("Transaction purpose");
        assertThat(purpose.authorName()).isEqualTo("Agent One");

        DealNoteDto note = out.get(2);
        assertThat(note.voiceDocumentId()).isEqualTo(3L);
        assertThat(note.createdAt()).isEqualTo(NOTE_AT);
        assertThat(note.body()).isNull();
    }

    @Test
    void aVersionCutOffExcludesLaterRecordings() {
        List<DealNoteDto> out = service.timeline(deal, PURPOSE_AT);

        assertThat(out).extracting(DealNoteDto::voiceDocumentId).containsExactly(null, 1L);
    }

    @Test
    void voiceOnlyDealHasNoOpeningEntry() {
        when(deal.getNotes()).thenReturn(null);

        assertThat(service.timeline(deal)).extracting(DealNoteDto::kind)
                .containsExactly(DealNoteDto.VOICE, DealNoteDto.VOICE);
    }

    private static Document doc(long id, DocumentType type, Instant at) {
        Document d = mock(Document.class);
        lenient().when(d.getId()).thenReturn(id);
        lenient().when(d.getDocumentType()).thenReturn(type);
        lenient().when(d.getUploadedByUserId()).thenReturn(AGENT_ID);
        lenient().when(d.getCreatedAt()).thenReturn(at);
        return d;
    }
}
