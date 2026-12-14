package com.fairtix.organizations.application;

import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import com.fairtix.audit.application.AuditService;
import com.fairtix.auth.domain.CustomUserPrincipal;
import com.fairtix.organizations.domain.OrgPermission;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

@Component
public class OrgScopeInterceptor implements HandlerInterceptor {

  private static final Logger log = LoggerFactory.getLogger(OrgScopeInterceptor.class);
  private static final String HEADER = "X-Organization-Id";
  /** Request attribute holding the organization the permission check passed for. */
  public static final String ORG_ID_ATTRIBUTE =
      "com.fairtix.organizations.application.OrgScopeInterceptor.orgId";

  private final OrganizationService orgService;
  private final AuditService auditService;

  public OrgScopeInterceptor(OrganizationService orgService, AuditService auditService) {
    this.orgService = orgService;
    this.auditService = auditService;
  }

  @Override
  public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (!(handler instanceof HandlerMethod method)) return true;

    OrgScoped scoped = method.getMethodAnnotation(OrgScoped.class);
    if (scoped == null) scoped = method.getBeanType().getAnnotation(OrgScoped.class);

    if (scoped == null) return true;

    UUID headerOrgId = parseUuid(request.getHeader(HEADER));
    UUID pathOrgId = pathOrgId(request);
    // The handler acts on the path's orgId, so the path wins and is the org checked.
    UUID orgId = pathOrgId != null ? pathOrgId : headerOrgId;
    UUID userId = currentUserId();

    if (orgId == null) {
      auditDenial(userId, null, scoped.value(), request, "missing-org-context");
      throw new AccessDeniedException("Missing organization context (X-Organization-Id header or orgId path variable)");
    }

    if (userId == null) {
      // Unauthenticated requests are rejected before audit can persist a NOT NULL user_id;
      // Spring Security will surface this as 401. Skip the audit row.
      throw new AccessDeniedException("Authentication required");
    }
    if (headerOrgId != null && pathOrgId != null && !headerOrgId.equals(pathOrgId)) {
      // A header naming one org must never authorise a request on another org's path.
      auditDenial(userId, pathOrgId, scoped.value(), request, "org-context-mismatch");
      throw new AccessDeniedException("X-Organization-Id does not match the organization in the path");
    }
    try {
      orgService.requirePermission(userId, orgId, scoped.value());
    } catch (AccessDeniedException denied) {
      auditDenial(userId, orgId, scoped.value(), request, "permission-denied");
      throw denied;
    }
    // Handlers without an orgId path variable read the checked org from here and must
    // confirm that the resources they touch belong to it.
    request.setAttribute(ORG_ID_ATTRIBUTE, orgId);
    return true;
  }

  private void auditDenial(UUID userId, UUID orgId, OrgPermission permission,
                           HttpServletRequest request, String reason) {
    if (userId == null) return;
    String details = String.format("permission=%s reason=%s method=%s path=%s",
        permission, reason, request.getMethod(), request.getRequestURI());
    try {
      auditService.log(userId, "ORG_ACCESS_DENIED", "ORGANIZATION", orgId, details);
    } catch (RuntimeException e) {
      // Audit failure must not mask the 403 the caller is about to see. Log it: the
      // AUDIT: line is written only after the row commits, so this is the only trace.
      log.warn("ORG_ACCESS_DENIED audit write failed user={} org={} permission={} reason={} error={}",
          userId, orgId, permission, reason, e.getClass().getSimpleName());
    }
  }

  private static UUID pathOrgId(HttpServletRequest request) {
    Object pathVars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
    if (pathVars instanceof Map<?, ?> map && map.get("orgId") instanceof String s) {
      return parseUuid(s);
    }
    return null;
  }

  private static UUID parseUuid(String value) {
    if (value == null || value.isBlank()) return null;
    try {
      return UUID.fromString(value.trim());
    } catch (IllegalArgumentException ignored) {
      return null;
    }
  }

  private UUID currentUserId() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null) return null;
    Object principal = auth.getPrincipal();
    if (principal instanceof CustomUserPrincipal p) return p.getUserId();
    return null;
  }
}
