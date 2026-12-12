package com.fairtix.venues.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.inventory.dto.ImportResultResponse;
import com.fairtix.venues.domain.Venue;
import com.fairtix.venues.infrastructure.VenueRepository;
import com.fairtix.venues.infrastructure.VenueSectionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class SectionImportFiniteValuesTest {

    @Mock VenueSectionRepository sectionRepository;
    @Mock VenueRepository venueRepository;
    @Mock AuditService auditService;

    SectionImportService service;
    final UUID venueId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        Venue venue = new Venue("Hall", "1 Main St", "City", "US", 100, null, null);
        lenient().when(venueRepository.findById(venueId)).thenReturn(Optional.of(venue));
        lenient().when(sectionRepository.findByVenue_Id(venueId)).thenReturn(List.of());
        service = new SectionImportService(sectionRepository, venueRepository, auditService);
    }

    private ImportResultResponse importRow(String row) {
        String csv = SectionImportService.EXPECTED_HEADER + "\n" + row + "\n";
        var file = new MockMultipartFile("file", "s.csv", "text/csv",
            csv.getBytes(StandardCharsets.UTF_8));
        return service.importSections(venueId, file, UUID.randomUUID());
    }

    @Test
    void acceptsNormalValues() {
        var result = importRow("A,10.5,-20,100,50,#1a73e8,1");
        assertThat(result.errors()).isEmpty();
        assertThat(result.imported()).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({
        "NaN,0,10,10,pos_x",
        "Infinity,0,10,10,pos_x",
        "-Infinity,0,10,10,pos_x",
        "0,NaN,10,10,pos_y",
        "0,Infinity,10,10,pos_y",
        "0,-Infinity,10,10,pos_y",
        "0,0,NaN,10,width",
        "0,0,Infinity,10,width",
        "0,0,-Infinity,10,width",
        "0,0,10,NaN,height",
        "0,0,10,Infinity,height",
        "0,0,10,-Infinity,height"
    })
    void rejectsNonFiniteNumbers(String x, String y, String w, String h, String field) {
        var result = importRow("A," + x + "," + y + "," + w + "," + h + ",#1a73e8,1");
        assertThat(result.imported()).isZero();
        assertThat(result.errors()).hasSize(1);
        assertThat(result.errors().get(0).message()).contains(field);
    }
}
