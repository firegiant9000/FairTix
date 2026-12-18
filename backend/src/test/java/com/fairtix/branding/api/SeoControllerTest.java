package com.fairtix.branding.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import com.fairtix.branding.application.PublicBrandingService;
import com.fairtix.branding.dto.EventPageDtos.PublicEventSummary;
import com.fairtix.events.domain.Event;
import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.infrastructure.OrganizationRepository;
import com.fairtix.venues.domain.Venue;

@ExtendWith(MockitoExtension.class)
class SeoControllerTest {

  private static final String BASE = "https://tickets.example.com";
  private static final Instant START = Instant.parse("2030-05-17T19:30:00Z");

  @Mock OrganizationRepository organizations;
  @Mock PublicBrandingService publicBranding;

  private SeoController controller;
  private final UUID orgId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    controller = new SeoController(organizations, publicBranding, BASE + "/");
  }

  private Organization org(String name, String slug) {
    Organization o = new Organization(name, slug, "a@b.c");
    ReflectionTestUtils.setField(o, "id", orgId);
    return o;
  }

  private Event event(String title, Venue venue, String slug) {
    Event e = new Event(title, venue, START, UUID.randomUUID());
    e.setSlug(slug);
    return e;
  }

  private Venue venue(String name, String city) {
    return new Venue(name, "1 Main St", city, "US", 100, null, null);
  }

  private void stubEvent(Organization o, Event e) {
    when(publicBranding.requireOrgBySlug(o.getSlug())).thenReturn(o);
    when(publicBranding.requireEventByOrgAndSlug(orgId, e.getSlug())).thenReturn(e);
  }

  // ---- robots ----

  @Test
  void robotsDisallowsPrivateSurfacesAndHasCleanSitemapLine() {
    String robots = controller.robots();

    assertThat(robots).contains("Disallow: /api/", "Disallow: /organizer/", "Disallow: /admin/");
    assertThat(robots).contains("Sitemap: " + BASE + "/sitemap.xml\n");
    assertThat(robots.replace("://", "")).doesNotContain("//");
  }

  // ---- sitemap ----

  @Test
  void sitemapEscapesSlugsSkipsNullEventSlugsAndSetsCacheHeader() {
    Organization o = org("Org", "a&b<c>\"d'");
    when(organizations.findAll()).thenReturn(List.of(o));
    when(publicBranding.listPublicEvents(orgId)).thenReturn(List.of(
        new PublicEventSummary(UUID.randomUUID(), "e&1<2>\"3'", "T", START, null, null, null),
        new PublicEventSummary(UUID.randomUUID(), null, "No slug", START, null, null, null)));

    ResponseEntity<String> res = controller.sitemap();

    assertThat(res.getHeaders().getFirst("Cache-Control")).isEqualTo("public, max-age=3600");
    String xml = res.getBody();
    assertThat(xml).contains("<loc>" + BASE + "/</loc>");
    String escOrg = "a&amp;b&lt;c&gt;&quot;d&apos;";
    assertThat(xml).contains("<loc>" + BASE + "/o/" + escOrg + "</loc>");
    assertThat(xml).contains(
        "<loc>" + BASE + "/o/" + escOrg + "/e/e&amp;1&lt;2&gt;&quot;3&apos;</loc>");
    assertThat(xml).doesNotContain("a&b").doesNotContain("/e/</loc>").doesNotContain("/e/null");
    assertThat(xml.split("/e/", -1)).hasSize(2);
    assertThat(xml.replace("://", "")).doesNotContain("//");
  }

  // ---- OG card ----

  @Test
  void ogDescriptionPrefersSeoDescription() {
    Organization o = org("Org", "org");
    Event e = event("Gig", venue("Hall", "X"), "gig");
    e.setSeoDescription("Custom blurb");
    stubEvent(o, e);

    Map<String, Object> doc = controller.eventOgCard("org", "gig");

    assertThat(doc).containsEntry("description", "Custom blurb")
        .containsEntry("og:description", "Custom blurb")
        .containsEntry("twitter:description", "Custom blurb")
        .containsEntry("url", BASE + "/o/org/e/gig")
        .containsEntry("og:site_name", "Org");
  }

  @Test
  void ogDescriptionFallsBackToTitleAtVenueWhenSeoDescriptionBlank() {
    Organization o = org("Org", "org");
    Event e = event("Gig", venue("Hall", "X"), "gig");
    e.setSeoDescription("   ");
    stubEvent(o, e);

    assertThat(controller.eventOgCard("org", "gig")).containsEntry("description", "Gig at Hall");
  }

  @Test
  void ogDescriptionFallsBackToTitleAloneWithoutVenue() {
    Organization o = org("Org", "org");
    Event e = event("Gig", null, "gig");
    stubEvent(o, e);

    assertThat(controller.eventOgCard("org", "gig")).containsEntry("description", "Gig");
  }

  @Test
  void ogTwitterCardDependsOnHeroImage() {
    Organization o = org("Org", "org");
    Event noImage = event("Gig", null, "gig");
    stubEvent(o, noImage);

    Map<String, Object> plain = controller.eventOgCard("org", "gig");
    assertThat(plain).containsEntry("twitter:card", "summary")
        .containsEntry("og:image", "").containsEntry("twitter:image", "");

    noImage.setHeroImageUrl("https://img.example.com/h.png");
    Map<String, Object> large = controller.eventOgCard("org", "gig");
    assertThat(large).containsEntry("twitter:card", "summary_large_image")
        .containsEntry("og:image", "https://img.example.com/h.png")
        .containsEntry("twitter:image", "https://img.example.com/h.png");
  }

  // ---- JSON-LD ----

  @Test
  @SuppressWarnings("unchecked")
  void jsonLdEmitsIsoInstantStartDateAndVenueLocation() {
    Organization o = org("Org", "org");
    Event e = event("Gig", venue("Hall", "Paris"), "gig");
    stubEvent(o, e);

    Map<String, Object> doc = controller.eventJsonLd("org", "gig");

    assertThat(doc).containsEntry("startDate", "2030-05-17T19:30:00Z")
        .containsEntry("@type", "Event")
        .containsEntry("url", BASE + "/o/org/e/gig")
        .containsEntry("description", "");
    Map<String, Object> loc = (Map<String, Object>) doc.get("location");
    assertThat(loc).containsEntry("name", "Hall").containsEntry("address", "Paris");
  }

  @Test
  @SuppressWarnings("unchecked")
  void jsonLdLocationNameIsEmptyWhenVenueNull() {
    Organization o = org("Org", "org");
    Event e = event("Gig", null, "gig");
    stubEvent(o, e);

    Map<String, Object> doc = controller.eventJsonLd("org", "gig");

    Map<String, Object> loc = (Map<String, Object>) doc.get("location");
    assertThat(loc).containsEntry("name", "").doesNotContainKey("address");
  }
}
