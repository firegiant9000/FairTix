package com.fairtix.branding.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fairtix.audit.application.AuditService;
import com.fairtix.branding.domain.EventSlugHistory;
import com.fairtix.branding.dto.EventPageDtos.EventPageResponse;
import com.fairtix.branding.dto.EventPageDtos.UpdateEventPageRequest;
import com.fairtix.branding.infrastructure.EventSlugHistoryRepository;
import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;

class EventPageServiceTest {

  private EventRepository events;
  private EventSlugHistoryRepository slugHistory;
  private AuditService audit;
  private EventPageService service;

  private final UUID orgId = UUID.randomUUID();
  private final UUID eventId = UUID.randomUUID();
  private final UUID actorId = UUID.randomUUID();
  private final Instant start = Instant.parse("2030-06-01T20:00:00Z");
  private Event event;

  @BeforeEach
  void setUp() {
    events = mock(EventRepository.class);
    slugHistory = mock(EventSlugHistoryRepository.class);
    audit = mock(AuditService.class);
    service = new EventPageService(events, slugHistory, audit);

    event = new Event("Show", null, start, UUID.randomUUID());
    event.setOrganizationId(orgId);
    event.setSlug("old-slug");
    when(events.findById(eventId)).thenReturn(Optional.of(event));
  }

  private static UpdateEventPageRequest req(String slug, Instant doors, List<String> tags,
                                            String seo) {
    return new UpdateEventPageRequest(slug, null, null, doors, null, null, null, tags, null, null,
        seo);
  }

  private static UpdateEventPageRequest blankTexts(String blank) {
    return new UpdateEventPageRequest(null, null, blank, null, blank, blank, blank, null, blank,
        blank, blank);
  }

  @Test
  void update_eventOfAnotherOrganization_isNotFound() {
    event.setOrganizationId(UUID.randomUUID());

    assertThatThrownBy(() -> service.update(orgId, eventId, req("new-slug", null, null, null),
        actorId)).isInstanceOf(ResourceNotFoundException.class);

    assertThat(event.getSlug()).isEqualTo("old-slug");
    verify(slugHistory, never()).save(any());
    verify(audit, never()).log(any(), anyString(), anyString(), any(), anyString());
  }

  @Test
  void update_eventWithNoOrganization_isNotFound() {
    event.setOrganizationId(null);

    assertThatThrownBy(() -> service.update(orgId, eventId, req("new-slug", null, null, null),
        actorId)).isInstanceOf(ResourceNotFoundException.class);

    verify(slugHistory, never()).save(any());
    verify(audit, never()).log(any(), anyString(), anyString(), any(), anyString());
  }

  @Test
  void update_unknownEvent_isNotFound() {
    UUID other = UUID.randomUUID();
    when(events.findById(other)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.update(orgId, other, req(null, null, null, null), actorId))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  @Test
  void update_changedSlug_savesOldSlugToHistory() {
    when(events.existsByOrganizationIdAndSlug(orgId, "new-slug")).thenReturn(false);

    service.update(orgId, eventId, req("New Slug", null, null, null), actorId);

    assertThat(event.getSlug()).isEqualTo("new-slug");
    ArgumentCaptor<EventSlugHistory> captor = ArgumentCaptor.forClass(EventSlugHistory.class);
    verify(slugHistory).save(captor.capture());
    assertThat(captor.getValue().getOldSlug()).isEqualTo("old-slug");
    assertThat(captor.getValue().getEventId()).isEqualTo(eventId);
    assertThat(captor.getValue().getOrganizationId()).isEqualTo(orgId);
  }

  @Test
  void update_takenSlug_isRefused() {
    when(events.existsByOrganizationIdAndSlug(orgId, "taken")).thenReturn(true);

    assertThatThrownBy(() -> service.update(orgId, eventId, req("taken", null, null, null),
        actorId)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("already in use");

    assertThat(event.getSlug()).isEqualTo("old-slug");
    verify(slugHistory, never()).save(any());
    verify(audit, never()).log(any(), anyString(), anyString(), any(), anyString());
  }

  @Test
  void update_unchangedSlug_savesNoHistory() {
    service.update(orgId, eventId, req("old-slug", null, null, null), actorId);

    assertThat(event.getSlug()).isEqualTo("old-slug");
    verify(slugHistory, never()).save(any());
    verify(events, never()).existsByOrganizationIdAndSlug(any(), anyString());
  }

  @Test
  void update_doorsOpenTimeAfterStart_isRefused() {
    assertThatThrownBy(() -> service.update(orgId, eventId,
        req(null, start.plusSeconds(1), null, null), actorId))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("doorsOpenTime");

    assertThat(event.getDoorsOpenTime()).isNull();
    verify(audit, never()).log(any(), anyString(), anyString(), any(), anyString());
  }

  @Test
  void update_doorsOpenTimeBeforeStart_isStored() {
    Instant doors = start.minusSeconds(3600);

    service.update(orgId, eventId, req(null, doors, null, null), actorId);

    assertThat(event.getDoorsOpenTime()).isEqualTo(doors);
  }

  @Test
  void update_moreThanTwelveAccessibilityTags_isRefused() {
    List<String> tags = Collections.nCopies(13, "ramp");

    assertThatThrownBy(() -> service.update(orgId, eventId, req(null, null, tags, null), actorId))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Too many accessibility tags");

    assertThat(event.getAccessibilityTags()).isNull();
  }

  @Test
  void update_twelveAccessibilityTags_areStoredCommaSeparated() {
    List<String> tags = Collections.nCopies(12, "ramp");

    service.update(orgId, eventId, req(null, null, tags, null), actorId);

    assertThat(event.getAccessibilityTags()).isEqualTo(String.join(",", tags));
  }

  @Test
  void update_seoDescriptionOver320Chars_isRefused() {
    String seo = "a".repeat(321);

    assertThatThrownBy(() -> service.update(orgId, eventId, req(null, null, null, seo), actorId))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("320");

    assertThat(event.getSeoDescription()).isNull();
  }

  @Test
  void update_seoDescriptionOf320Chars_isStored() {
    String seo = "a".repeat(320);

    service.update(orgId, eventId, req(null, null, null, seo), actorId);

    assertThat(event.getSeoDescription()).isEqualTo(seo);
  }

  @Test
  void update_blankOptionalTextFields_areStoredAsNull() {
    event.setSetTimes("8pm");
    event.setAccessibilityInfo("step free");
    event.setParkingInfo("lot A");
    event.setTransitInfo("bus 1");
    event.setSeoDescription("old");

    EventPageResponse response = service.update(orgId, eventId, blankTexts("   "), actorId);

    assertThat(event.getDescriptionMarkdown()).isNull();
    assertThat(event.getSetTimes()).isNull();
    assertThat(event.getAgeRestriction()).isNull();
    assertThat(event.getAccessibilityInfo()).isNull();
    assertThat(event.getParkingInfo()).isNull();
    assertThat(event.getTransitInfo()).isNull();
    assertThat(event.getSeoDescription()).isNull();
    assertThat(response.accessibilityTags()).isEmpty();
  }

  @Test
  void update_blankAccessibilityTags_areStoredAsNull() {
    event.setAccessibilityTags("ramp");

    service.update(orgId, eventId, req(null, null, List.of(" ", ""), null), actorId);

    assertThat(event.getAccessibilityTags()).isNull();
  }

  @Test
  void update_success_auditsEventPageUpdated() {
    service.update(orgId, eventId, req("new-slug", null, null, "  hello  "), actorId);

    assertThat(event.getSeoDescription()).isEqualTo("hello");
    verify(audit).log(actorId, "EVENT_PAGE_UPDATED", "EVENT", eventId,
        "Event page updated for event " + eventId);
  }
}
