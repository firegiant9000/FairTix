package com.fairtix.branding.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fairtix.branding.dto.EventPageDtos.PublicEventSummary;
import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.events.domain.Event;
import com.fairtix.events.domain.EventStatus;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.infrastructure.OrganizationRepository;
import com.fairtix.venues.domain.Venue;

class PublicBrandingServiceTest {

  private static final Set<EventStatus> LISTED = EnumSet.of(EventStatus.PUBLISHED, EventStatus.ACTIVE);

  private OrganizationRepository organizations;
  private EventRepository events;
  private PublicBrandingService service;

  @BeforeEach
  void setUp() {
    organizations = mock(OrganizationRepository.class);
    events = mock(EventRepository.class);
    service = new PublicBrandingService(organizations, events);
  }

  private static Event event(EventStatus status, String slug, Venue venue) {
    Event e = mock(Event.class);
    when(e.getId()).thenReturn(UUID.randomUUID());
    when(e.getStatus()).thenReturn(status);
    when(e.getSlug()).thenReturn(slug);
    when(e.getTitle()).thenReturn("Title " + slug);
    when(e.getStartTime()).thenReturn(Instant.parse("2030-01-01T20:00:00Z"));
    when(e.getHeroImageUrl()).thenReturn("https://img.example.com/" + slug + ".png");
    when(e.getVenue()).thenReturn(venue);
    return e;
  }

  private static Venue venue(String name, String city) {
    Venue v = mock(Venue.class);
    when(v.getName()).thenReturn(name);
    when(v.getCity()).thenReturn(city);
    return v;
  }

  @Test
  void listPublicEventsKeepsOnlyPublishedAndActiveForEveryStatus() {
    UUID orgId = UUID.randomUUID();
    List<Event> all = new ArrayList<>();
    for (EventStatus status : EventStatus.values()) {
      all.add(event(status, "slug-" + status.name().toLowerCase(), null));
    }
    when(events.findAllByOrganizationIdOrderByStartTimeDesc(orgId)).thenReturn(all);

    List<PublicEventSummary> result = service.listPublicEvents(orgId);

    List<String> expectedSlugs = new ArrayList<>();
    for (EventStatus status : EventStatus.values()) {
      if (LISTED.contains(status)) {
        expectedSlugs.add("slug-" + status.name().toLowerCase());
      }
    }
    assertThat(expectedSlugs).hasSize(2);
    assertThat(result).extracting(PublicEventSummary::slug).containsExactlyElementsOf(expectedSlugs);
  }

  @Test
  void listPublicEventsKeepsRepositoryOrder() {
    UUID orgId = UUID.randomUUID();
    Event first = event(EventStatus.ACTIVE, "later", null);
    Event dropped = event(EventStatus.DRAFT, "draft", null);
    Event second = event(EventStatus.PUBLISHED, "earlier", null);
    when(events.findAllByOrganizationIdOrderByStartTimeDesc(orgId))
        .thenReturn(List.of(first, dropped, second));

    List<PublicEventSummary> result = service.listPublicEvents(orgId);

    assertThat(result).extracting(PublicEventSummary::slug).containsExactly("later", "earlier");
  }

  @Test
  void listPublicEventsMapsFieldsAndVenue() {
    UUID orgId = UUID.randomUUID();
    Event e = event(EventStatus.PUBLISHED, "show", venue("Test Hall", "Testville"));
    when(events.findAllByOrganizationIdOrderByStartTimeDesc(orgId)).thenReturn(List.of(e));

    PublicEventSummary s = service.listPublicEvents(orgId).get(0);

    assertThat(s.id()).isEqualTo(e.getId());
    assertThat(s.slug()).isEqualTo("show");
    assertThat(s.title()).isEqualTo("Title show");
    assertThat(s.startTime()).isEqualTo(Instant.parse("2030-01-01T20:00:00Z"));
    assertThat(s.heroImageUrl()).isEqualTo("https://img.example.com/show.png");
    assertThat(s.venueName()).isEqualTo("Test Hall");
    assertThat(s.venueCity()).isEqualTo("Testville");
  }

  @Test
  void listPublicEventsWithNullVenueGivesNullVenueNameAndCity() {
    UUID orgId = UUID.randomUUID();
    Event e = event(EventStatus.ACTIVE, "no-venue", null);
    when(events.findAllByOrganizationIdOrderByStartTimeDesc(orgId)).thenReturn(List.of(e));

    PublicEventSummary s = service.listPublicEvents(orgId).get(0);

    assertThat(s.venueName()).isNull();
    assertThat(s.venueCity()).isNull();
  }

  @Test
  void findEventByOrgAndSlugWithNullSlugReturnsEmptyWithoutQueryingRepository() {
    Optional<Event> result = service.findEventByOrgAndSlug(UUID.randomUUID(), null);

    assertThat(result).isEmpty();
    verifyNoInteractions(events);
  }

  @Test
  void findEventByOrgAndSlugDelegatesToRepositoryForNonNullSlug() {
    UUID orgId = UUID.randomUUID();
    Event e = event(EventStatus.ACTIVE, "show", null);
    when(events.findByOrganizationIdAndSlug(orgId, "show")).thenReturn(Optional.of(e));

    assertThat(service.findEventByOrgAndSlug(orgId, "show")).containsSame(e);
  }

  @Test
  void requireOrgBySlugThrowsWhenMissing() {
    when(organizations.findBySlug("missing")).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.requireOrgBySlug("missing"))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  @Test
  void requireOrgBySlugReturnsOrganizationWhenPresent() {
    Organization org = mock(Organization.class);
    when(organizations.findBySlug("acme")).thenReturn(Optional.of(org));

    assertThat(service.requireOrgBySlug("acme")).isSameAs(org);
  }

  @Test
  void requireEventByOrgAndSlugThrowsWhenMissing() {
    UUID orgId = UUID.randomUUID();
    when(events.findByOrganizationIdAndSlug(orgId, "missing")).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.requireEventByOrgAndSlug(orgId, "missing"))
        .isInstanceOf(ResourceNotFoundException.class);
  }
}
