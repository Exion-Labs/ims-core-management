package com.ims.collaboration.application;

import com.ims.collaboration.domain.model.Note;
import com.ims.collaboration.infrastructure.persistence.NoteRepository;
import com.ims.collaboration.spi.SearchContributor;
import com.ims.common.audit.AuditRecorder;
import com.ims.shared.exception.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NoteServiceTest {

    @Mock
    private NoteRepository noteRepository;

    @Mock
    private AuditRecorder auditRecorder;

    @InjectMocks
    private NoteService service;

    @Test
    void crudAndSearchNotes() {
        UUID entityId = UUID.randomUUID();
        UUID noteId = UUID.randomUUID();
        Note note = new Note();
        note.setId(noteId);
        note.setEntityType("Part");
        note.setEntityId(entityId);
        note.setContent("Check resistor tolerance");

        when(noteRepository.save(any(Note.class))).thenReturn(note);
        NoteService.NoteView created = service.createNote("Part", entityId, "Check resistor tolerance");
        assertThat(created.content()).isEqualTo("Check resistor tolerance");
        verify(auditRecorder).record(any());

        when(noteRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("Part", entityId)).thenReturn(List.of(note));
        assertThat(service.listNotes("Part", entityId)).hasSize(1);

        when(noteRepository.searchByTrigram(eq("resistor"), any())).thenReturn(List.of(note));
        List<SearchContributor.SearchHit> hits = service.search("resistor");
        assertThat(hits).hasSize(1);
        assertThat(hits.getFirst().href()).isEqualTo("/parts/" + entityId);

        when(noteRepository.findById(noteId)).thenReturn(Optional.of(note));
        service.deleteNote(noteId);
        verify(noteRepository).delete(note);

        UUID missing = UUID.randomUUID();
        when(noteRepository.findById(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteNote(missing)).isInstanceOf(ResourceNotFoundException.class);
    }
}
