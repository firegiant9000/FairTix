package com.fairtix.notifications.application;

import com.fairtix.notifications.domain.NotificationPreference;
import com.fairtix.notifications.dto.NotificationPreferenceRequest;
import com.fairtix.notifications.infrastructure.NotificationPreferenceRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pure unit coverage of preference reads and updates: default creation on
 * first read, full update, and the optional emailSupport rule (null keeps the
 * stored value).
 */
class NotificationPreferenceServiceTest {

  private NotificationPreferenceRepository repository;
  private NotificationPreferenceService service;
  private UUID userId;

  @BeforeEach
  void setUp() {
    repository = mock(NotificationPreferenceRepository.class);
    when(repository.save(any(NotificationPreference.class)))
        .thenAnswer(inv -> inv.getArgument(0));
    service = new NotificationPreferenceService(repository);
    userId = UUID.randomUUID();
  }

  // ---- getPreferences ----

  @Test
  void getPreferencesReturnsStoredRowWithoutSaving() {
    NotificationPreference stored = new NotificationPreference(userId);
    when(repository.findById(userId)).thenReturn(Optional.of(stored));

    NotificationPreference result = service.getPreferences(userId);

    assertThat(result).isSameAs(stored);
    verify(repository, never()).save(any(NotificationPreference.class));
  }

  @Test
  void getPreferencesCreatesAndSavesDefaultWhenNoRowExists() {
    when(repository.findById(userId)).thenReturn(Optional.empty());

    NotificationPreference result = service.getPreferences(userId);

    ArgumentCaptor<NotificationPreference> saved =
        ArgumentCaptor.forClass(NotificationPreference.class);
    verify(repository).save(saved.capture());
    assertThat(saved.getValue().getUserId()).isEqualTo(userId);
    assertThat(result).isSameAs(saved.getValue());
    assertThat(result.getUserId()).isEqualTo(userId);
  }

  // ---- updatePreferences ----

  @Test
  void updateAppliesAllFlagsFromRequestToExistingRow() {
    NotificationPreference stored = new NotificationPreference(userId);
    stored.setEmailOrder(true);
    stored.setEmailTicket(true);
    stored.setEmailHold(false);
    stored.setEmailMarketing(false);
    when(repository.findById(userId)).thenReturn(Optional.of(stored));

    NotificationPreference result = service.updatePreferences(
        userId, new NotificationPreferenceRequest(false, false, true, true, true));

    assertThat(result).isSameAs(stored);
    assertThat(result.isEmailOrder()).isFalse();
    assertThat(result.isEmailTicket()).isFalse();
    assertThat(result.isEmailHold()).isTrue();
    assertThat(result.isEmailMarketing()).isTrue();
    verify(repository).save(stored);
  }

  @Test
  void updateWithNullEmailSupportKeepsStoredFalse() {
    NotificationPreference stored = new NotificationPreference(userId);
    stored.setEmailSupport(false);
    when(repository.findById(userId)).thenReturn(Optional.of(stored));

    NotificationPreference result = service.updatePreferences(
        userId, new NotificationPreferenceRequest(true, true, true, true, null));

    assertThat(result.isEmailSupport()).isFalse();
    verify(repository).save(stored);
  }

  @Test
  void updateWithNullEmailSupportKeepsStoredTrue() {
    NotificationPreference stored = new NotificationPreference(userId);
    stored.setEmailSupport(true);
    when(repository.findById(userId)).thenReturn(Optional.of(stored));

    NotificationPreference result = service.updatePreferences(
        userId, new NotificationPreferenceRequest(true, true, true, true, null));

    assertThat(result.isEmailSupport()).isTrue();
    verify(repository).save(stored);
  }

  @Test
  void updateWithNonNullEmailSupportOverridesExistingValue() {
    NotificationPreference stored = new NotificationPreference(userId);
    stored.setEmailSupport(false);
    when(repository.findById(userId)).thenReturn(Optional.of(stored));

    NotificationPreference enabled = service.updatePreferences(
        userId, new NotificationPreferenceRequest(true, true, true, true, true));
    assertThat(enabled.isEmailSupport()).isTrue();

    NotificationPreference disabled = service.updatePreferences(
        userId, new NotificationPreferenceRequest(true, true, true, true, false));
    assertThat(disabled.isEmailSupport()).isFalse();
  }

  @Test
  void updateCreatesRowForUserWhenNoneExistsAndAppliesRequest() {
    when(repository.findById(userId)).thenReturn(Optional.empty());

    NotificationPreference result = service.updatePreferences(
        userId, new NotificationPreferenceRequest(false, false, true, true, false));

    ArgumentCaptor<NotificationPreference> saved =
        ArgumentCaptor.forClass(NotificationPreference.class);
    verify(repository).save(saved.capture());
    assertThat(saved.getValue().getUserId()).isEqualTo(userId);
    assertThat(result).isSameAs(saved.getValue());
    assertThat(result.isEmailOrder()).isFalse();
    assertThat(result.isEmailTicket()).isFalse();
    assertThat(result.isEmailHold()).isTrue();
    assertThat(result.isEmailMarketing()).isTrue();
    assertThat(result.isEmailSupport()).isFalse();
  }
}
