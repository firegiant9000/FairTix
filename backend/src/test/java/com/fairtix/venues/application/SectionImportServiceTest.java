package com.fairtix.venues.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.inventory.dto.ImportResultResponse;
import com.fairtix.venues.domain.Venue;
import com.fairtix.venues.domain.VenueSection;
import com.fairtix.venues.infrastructure.VenueRepository;
import com.fairtix.venues.infrastructure.VenueSectionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SectionImportServiceTest {

    private static final String HEADER = "name,pos_x,pos_y,width,height,color,sort_order";

    @Mock private VenueSectionRepository sectionRepository;
    @Mock private VenueRepository venueRepository;
    @Mock private AuditService auditService;

    private SectionImportService service;
    private final UUID venueId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new SectionImportService(sectionRepository, venueRepository, auditService);
        when(venueRepository.findById(venueId)).thenReturn(Optional.of(mock(Venue.class)));
        lenient().when(sectionRepository.findByVenue_Id(venueId)).thenReturn(List.of());
    }

    private ImportResultResponse run(String csv) {
        var file = new MockMultipartFile("file", "sections.csv", "text/csv",
            csv.getBytes(StandardCharsets.UTF_8));
        return service.importSections(venueId, file, actorId);
    }

    private void assertSingleRowError(String csv, int row, String message) {
        var result = run(csv);
        assertThat(result.imported()).isZero();
        assertThat(result.skipped()).isZero();
        assertThat(result.errors())
            .containsExactly(new ImportResultResponse.RowError(row, message));
    }

    @Test
    void wrongHeaderIsBadRequest() {
        assertThatThrownBy(() -> run("title,x,y\nA,1,1,10,10,#112233,1\n"))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(sectionRepository, never()).saveAll(anyList());
        verify(auditService, never()).log(any(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void emptyFileReturnsEmptyResultWithoutSavingOrAudit() {
        var result = run("");

        assertThat(result).isEqualTo(new ImportResultResponse(0, 0, List.of()));
        verify(sectionRepository, never()).saveAll(anyList());
        verify(auditService, never()).log(any(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void rowWithFewerThanSevenColumnsIsRejected() {
        assertSingleRowError(HEADER + "\nA,1,1,10,10,#112233\n", 2,
            "Expected 7 columns: name,pos_x,pos_y,width,height,color,sort_order");
    }

    @Test
    void emptyNameIsRejected() {
        assertSingleRowError(HEADER + "\n  ,1,1,10,10,#112233,1\n", 2, "name is required");
    }

    @Test
    void nonNumericWidthIsRejected() {
        assertSingleRowError(HEADER + "\nA,1,1,abc,10,#112233,1\n", 2, "invalid width: abc");
    }

    @Test
    void nonNumericHeightIsRejected() {
        assertSingleRowError(HEADER + "\nA,1,1,10,xyz,#112233,1\n", 2, "invalid height: xyz");
    }

    @Test
    void zeroWidthIsRejected() {
        assertSingleRowError(HEADER + "\nA,1,1,0,10,#112233,1\n", 2,
            "width and height must be positive");
    }

    @Test
    void negativeHeightIsRejected() {
        assertSingleRowError(HEADER + "\nA,1,1,10,-5,#112233,1\n", 2,
            "width and height must be positive");
    }

    @Test
    void colourWithoutHashIsRejected() {
        assertSingleRowError(HEADER + "\nA,1,1,10,10,112233,1\n", 2,
            "color must be a 6-digit hex code (e.g. #1a73e8)");
    }

    @Test
    void colourWithWrongLengthIsRejected() {
        assertSingleRowError(HEADER + "\nA,1,1,10,10,#123,1\n", 2,
            "color must be a 6-digit hex code (e.g. #1a73e8)");
    }

    @Test
    void colourWithNonHexDigitsIsRejected() {
        assertSingleRowError(HEADER + "\nA,1,1,10,10,#12345G,1\n", 2,
            "color must be a 6-digit hex code (e.g. #1a73e8)");
    }

    @Test
    void duplicateNameWithinFileIsSkippedCaseInsensitively() {
        var result = run(HEADER + "\nMain,1,1,10,10,#112233,1\nMAIN,2,2,10,10,#112233,2\n");

        assertThat(result.imported()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(result.errors()).isEmpty();
        assertThat(savedSections()).extracting(VenueSection::getName).containsExactly("Main");
    }

    @Test
    void nameMatchingExistingSectionIsSkippedCaseInsensitively() {
        var existing = mock(VenueSection.class);
        when(existing.getName()).thenReturn("Balcony");
        when(sectionRepository.findByVenue_Id(venueId)).thenReturn(List.of(existing));

        var result = run(HEADER + "\nbalcony,1,1,10,10,#112233,1\nStalls,2,2,10,10,#112233,2\n");

        assertThat(result.imported()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(result.errors()).isEmpty();
        assertThat(savedSections()).extracting(VenueSection::getName).containsExactly("Stalls");
    }

    @Test
    void validFileSavesOnceAndWritesOneAuditEntry() {
        var result = run(HEADER + "\nStalls,1.5,2.5,10,20,#1a73e8,3\nBalcony,5,6,30,40,#FFFFFF,4\n");

        assertThat(result).isEqualTo(new ImportResultResponse(2, 0, List.of()));

        var saved = savedSections();
        assertThat(saved).hasSize(2);
        assertThat(saved.get(0).getName()).isEqualTo("Stalls");
        assertThat(saved.get(0).getWidth()).isEqualTo(10.0);
        assertThat(saved.get(0).getHeight()).isEqualTo(20.0);
        assertThat(saved.get(0).getColor()).isEqualTo("#1a73e8");
        assertThat(saved.get(0).getSortOrder()).isEqualTo(3);
        assertThat(saved.get(1).getName()).isEqualTo("Balcony");

        verify(auditService, times(1)).log(eq(actorId), eq("IMPORT_SECTIONS"),
            eq("VENUE_SECTION"), eq(venueId),
            eq("Imported 2 sections, skipped 0 duplicates, 0 row errors"));
    }

    @SuppressWarnings("unchecked")
    private List<VenueSection> savedSections() {
        ArgumentCaptor<List<VenueSection>> captor = ArgumentCaptor.forClass(List.class);
        verify(sectionRepository, times(1)).saveAll(captor.capture());
        return captor.getValue();
    }
}
