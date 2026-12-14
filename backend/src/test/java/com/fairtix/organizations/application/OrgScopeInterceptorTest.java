package com.fairtix.organizations.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import com.fairtix.audit.application.AuditService;
import com.fairtix.auth.domain.CustomUserPrincipal;
import com.fairtix.organizations.domain.OrgPermission;

/**
 * Which organization {@link OrgScopeInterceptor} checks. Handlers act on the path's
 * {@code orgId}, so a header naming another org must never authorise the request.
 *
 * <p>Red on {@code 5214294}: the header won over the path, so a member of org A sending
 * {@code X-Organization-Id: A} passed the check on a request to org B's path.
 */
class OrgScopeInterceptorTest {

  static class StubController {
    @OrgScoped(OrgPermission.SETTINGS_WRITE)
    public void update() {}
  }

  private final UUID user = UUID.randomUUID();
  private final UUID orgA = UUID.randomUUID();
  private final UUID orgB = UUID.randomUUID();
  private OrganizationService orgService;
  private AuditService audit;
  private OrgScopeInterceptor interceptor;
  private HandlerMethod handler;

  @BeforeEach
  void setUp() throws Exception {
    orgService = mock(OrganizationService.class);
    audit = mock(AuditService.class);
    interceptor = new OrgScopeInterceptor(orgService, audit);
    handler = new HandlerMethod(new StubController(), StubController.class.getMethod("update"));
    var principal = new CustomUserPrincipal(user, "member@example.test", "", List.of());
    SecurityContextHolder.getContext().setAuthentication(
        new UsernamePasswordAuthenticationToken(principal, null, List.of()));
  }

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void headerForOneOrg_onAnotherOrgsPath_isDeniedAndAudited() {
    MockHttpServletRequest request = request(orgA.toString(), orgB.toString());

    assertThatThrownBy(() -> interceptor.preHandle(request, new MockHttpServletResponse(), handler))
        .isInstanceOf(AccessDeniedException.class);

    verify(orgService, never()).requirePermission(any(), any(), any());
    verify(audit).log(eq(user), eq("ORG_ACCESS_DENIED"), eq("ORGANIZATION"), eq(orgB),
        contains("reason=org-context-mismatch"));
    assertThat(request.getAttribute(OrgScopeInterceptor.ORG_ID_ATTRIBUTE)).isNull();
  }

  @Test
  void matchingHeaderAndPath_checksThatOrg() throws Exception {
    MockHttpServletRequest request = request(orgB.toString(), orgB.toString());

    assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), handler)).isTrue();

    verify(orgService).requirePermission(user, orgB, OrgPermission.SETTINGS_WRITE);
    assertThat(request.getAttribute(OrgScopeInterceptor.ORG_ID_ATTRIBUTE)).isEqualTo(orgB);
  }

  @Test
  void pathOnly_checksThePathOrg() throws Exception {
    MockHttpServletRequest request = request(null, orgB.toString());

    assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), handler)).isTrue();

    verify(orgService).requirePermission(user, orgB, OrgPermission.SETTINGS_WRITE);
    assertThat(request.getAttribute(OrgScopeInterceptor.ORG_ID_ATTRIBUTE)).isEqualTo(orgB);
  }

  @Test
  void headerOnly_checksTheHeaderOrgAndExposesIt() throws Exception {
    MockHttpServletRequest request = request(orgA.toString(), null);

    assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), handler)).isTrue();

    verify(orgService).requirePermission(user, orgA, OrgPermission.SETTINGS_WRITE);
    assertThat(request.getAttribute(OrgScopeInterceptor.ORG_ID_ATTRIBUTE)).isEqualTo(orgA);
  }

  @Test
  void malformedHeader_withAPath_checksThePathOrg() throws Exception {
    MockHttpServletRequest request = request("not-a-uuid", orgB.toString());

    assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), handler)).isTrue();

    verify(orgService).requirePermission(user, orgB, OrgPermission.SETTINGS_WRITE);
  }

  @Test
  void noOrgContext_isDenied() {
    MockHttpServletRequest request = request("not-a-uuid", null);

    assertThatThrownBy(() -> interceptor.preHandle(request, new MockHttpServletResponse(), handler))
        .isInstanceOf(AccessDeniedException.class);

    verify(orgService, never()).requirePermission(any(), any(), any());
  }

  private static MockHttpServletRequest request(String header, String pathOrgId) {
    MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/organizations/x/branding");
    if (header != null) {
      request.addHeader("X-Organization-Id", header);
    }
    if (pathOrgId != null) {
      request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("orgId", pathOrgId));
    }
    return request;
  }
}
