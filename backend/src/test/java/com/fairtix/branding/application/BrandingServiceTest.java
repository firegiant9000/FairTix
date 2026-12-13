package com.fairtix.branding.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fairtix.audit.application.AuditService;
import com.fairtix.branding.dto.BrandingDtos.UpdateBrandingRequest;
import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.infrastructure.OrganizationRepository;

class BrandingServiceTest {

  private OrganizationRepository organizations;
  private AuditService audit;
  private BrandingService service;

  private UUID orgId;
  private UUID actorId;
  private Organization org;

  @BeforeEach
  void setUp() {
    organizations = mock(OrganizationRepository.class);
    audit = mock(AuditService.class);
    service = new BrandingService(organizations, audit);

    orgId = UUID.randomUUID();
    actorId = UUID.randomUUID();
    org = new Organization("Blue Note", "blue-note", "owner@example.com");
    org.setLogoUrl("https://cdn.example.com/old.svg");
    org.setPrimaryColor("#111111");
    org.setEmailSenderName("Old Sender");
    org.setEmailReplyTo("old@example.com");
    org.setDarkModeEnabled(true);
    org.setStatementDescriptorSuffix("OLD SUFFIX");
    when(organizations.findById(orgId)).thenReturn(Optional.of(org));
  }

  private static UpdateBrandingRequest request(
      String logoUrl, String color, String sender, String replyTo, Boolean dark, String suffix) {
    return new UpdateBrandingRequest(logoUrl, color, sender, replyTo, dark, suffix);
  }

  private void assertOriginalValues() {
    assertThat(org.getLogoUrl()).isEqualTo("https://cdn.example.com/old.svg");
    assertThat(org.getPrimaryColor()).isEqualTo("#111111");
    assertThat(org.getEmailSenderName()).isEqualTo("Old Sender");
    assertThat(org.getEmailReplyTo()).isEqualTo("old@example.com");
    assertThat(org.isDarkModeEnabled()).isTrue();
    assertThat(org.getStatementDescriptorSuffix()).isEqualTo("OLD SUFFIX");
  }

  @Test
  void unknownOrgThrowsNotFoundAndWritesNoAudit() {
    UUID missing = UUID.randomUUID();
    when(organizations.findById(missing)).thenReturn(Optional.empty());

    assertThatThrownBy(() ->
        service.update(missing, request(null, null, null, null, null, null), actorId))
        .isInstanceOf(ResourceNotFoundException.class);

    verify(audit, never()).log(any(), anyString(), anyString(), any(), anyString());
  }

  @Test
  void allNullRequestChangesNothingAndWritesNoAudit() {
    Organization result =
        service.update(orgId, request(null, null, null, null, null, null), actorId);

    assertThat(result).isSameAs(org);
    assertOriginalValues();
    verify(audit, never()).log(any(), anyString(), anyString(), any(), anyString());
  }

  @Test
  void allFieldsAreStoredAsNormalisedValues() {
    service.update(orgId, request(
        "  https://cdn.example.com/logo.svg  ",
        "#A1B2C3",
        "  Blue Note NYC  ",
        "  Box@Example.COM  ",
        false,
        "  BLUENOTE NYC  "), actorId);

    assertThat(org.getLogoUrl()).isEqualTo("https://cdn.example.com/logo.svg");
    assertThat(org.getPrimaryColor()).isEqualTo("#a1b2c3");
    assertThat(org.getEmailSenderName()).isEqualTo("Blue Note NYC");
    assertThat(org.getEmailReplyTo()).isEqualTo("box@example.com");
    assertThat(org.isDarkModeEnabled()).isFalse();
    assertThat(org.getStatementDescriptorSuffix()).isEqualTo("BLUENOTE NYC");
  }

  @Test
  void partialUpdateLeavesOtherFieldsUntouched() {
    service.update(orgId, request(null, "#A1B2C3", null, null, null, null), actorId);

    assertThat(org.getPrimaryColor()).isEqualTo("#a1b2c3");
    assertThat(org.getLogoUrl()).isEqualTo("https://cdn.example.com/old.svg");
    assertThat(org.getEmailSenderName()).isEqualTo("Old Sender");
    assertThat(org.getEmailReplyTo()).isEqualTo("old@example.com");
    assertThat(org.isDarkModeEnabled()).isTrue();
    assertThat(org.getStatementDescriptorSuffix()).isEqualTo("OLD SUFFIX");
  }

  @Test
  void blankValueIsNormalisedToNullAndCountsAsChange() {
    service.update(orgId, request("   ", null, null, null, null, null), actorId);

    assertThat(org.getLogoUrl()).isNull();
    verify(audit, times(1)).log(any(), anyString(), anyString(), any(), anyString());
  }

  @Test
  void darkModeFalseCountsAsAChange() {
    service.update(orgId, request(null, null, null, null, false, null), actorId);

    assertThat(org.isDarkModeEnabled()).isFalse();
    verify(audit, times(1)).log(actorId, "ORG_BRANDING_UPDATED", "ORGANIZATION", orgId,
        "Branding updated for org " + orgId);
  }

  @Test
  void changeWritesExactlyOneAuditWithActorAndOrgIds() {
    service.update(orgId, request(
        "https://cdn.example.com/logo.svg", "#A1B2C3", null, null, null, null), actorId);

    verify(audit, times(1)).log(actorId, "ORG_BRANDING_UPDATED", "ORGANIZATION", orgId,
        "Branding updated for org " + orgId);
  }

  @Test
  void validatorExceptionPropagatesWithNoAudit() {
    assertThatThrownBy(() ->
        service.update(orgId, request(null, "red", null, null, null, null), actorId))
        .isInstanceOf(IllegalArgumentException.class);

    verify(audit, never()).log(any(), anyString(), anyString(), any(), anyString());
  }
}
