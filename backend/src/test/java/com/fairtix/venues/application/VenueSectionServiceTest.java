package com.fairtix.venues.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.venues.domain.Venue;
import com.fairtix.venues.domain.VenueSection;
import com.fairtix.venues.dto.CreateVenueSectionRequest;
import com.fairtix.venues.dto.UpdateVenueSectionRequest;
import com.fairtix.venues.infrastructure.VenueRepository;
import com.fairtix.venues.infrastructure.VenueSectionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VenueSectionServiceTest {

    @Mock private VenueSectionRepository sectionRepository;
    @Mock private VenueRepository venueRepository;
    @Mock private AuditService auditService;
    @InjectMocks private VenueSectionService service;

    private Venue venueWithId(UUID id) {
        Venue venue = mock(Venue.class);
        when(venue.getId()).thenReturn(id);
        return venue;
    }

    @Test
    void createWithoutTypeOrColourDefaultsToStandardAndGreyColour() {
        UUID venueId = UUID.randomUUID();
        when(venueRepository.findById(venueId)).thenReturn(Optional.of(mock(Venue.class)));
        when(sectionRepository.save(any(VenueSection.class))).thenAnswer(inv -> inv.getArgument(0));

        service.createSection(venueId,
            new CreateVenueSectionRequest("A", null, 0, 0, 100, 100, null, 1),
            UUID.randomUUID());

        ArgumentCaptor<VenueSection> captor = ArgumentCaptor.forClass(VenueSection.class);
        verify(sectionRepository).save(captor.capture());
        assertThat(captor.getValue().getSectionType()).isEqualTo("STANDARD");
        assertThat(captor.getValue().getColor()).isEqualTo("#E0E0E0");
    }

    @Test
    void createForUnknownVenueIsRefused() {
        UUID venueId = UUID.randomUUID();
        when(venueRepository.findById(venueId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createSection(venueId,
            new CreateVenueSectionRequest("A", null, 0, 0, 100, 100, null, 1),
            UUID.randomUUID()))
            .isInstanceOf(ResourceNotFoundException.class);

        verify(sectionRepository, never()).save(any());
    }

    @Test
    void updateThroughAnotherVenuesIdIsRefused() {
        UUID requestedVenueId = UUID.randomUUID();
        UUID ownerVenueId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        VenueSection section = new VenueSection(venueWithId(ownerVenueId),
            "A", "STANDARD", 0, 0, 100, 100, "#E0E0E0", 0);
        when(sectionRepository.findById(sectionId)).thenReturn(Optional.of(section));

        assertThatThrownBy(() -> service.updateSection(requestedVenueId, sectionId,
            new UpdateVenueSectionRequest("B", null, 0, 0, 100, 100, null, 0),
            UUID.randomUUID()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Section " + sectionId + " does not belong to venue " + requestedVenueId);

        verify(sectionRepository, never()).save(any());
    }

    @Test
    void deleteThroughAnotherVenuesIdIsRefused() {
        UUID requestedVenueId = UUID.randomUUID();
        UUID ownerVenueId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        VenueSection section = new VenueSection(venueWithId(ownerVenueId),
            "A", "STANDARD", 0, 0, 100, 100, "#E0E0E0", 0);
        when(sectionRepository.findById(sectionId)).thenReturn(Optional.of(section));

        assertThatThrownBy(() -> service.deleteSection(requestedVenueId, sectionId, UUID.randomUUID()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Section " + sectionId + " does not belong to venue " + requestedVenueId);

        verify(sectionRepository, never()).delete(any());
    }

    @Test
    void updateOfUnknownSectionIsRefused() {
        UUID venueId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        when(sectionRepository.findById(sectionId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateSection(venueId, sectionId,
            new UpdateVenueSectionRequest("B", null, 0, 0, 100, 100, null, 0),
            UUID.randomUUID()))
            .isInstanceOf(ResourceNotFoundException.class);

        verify(sectionRepository, never()).save(any());
    }
}
