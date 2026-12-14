package com.fairtix.holds;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairtix.auth.WithMockPrincipal;
import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.holds.application.CompService;
import com.fairtix.holds.application.EventHoldService;
import com.fairtix.holds.domain.HoldCategory;
import com.fairtix.holds.dto.CreateEventHoldRequest;
import com.fairtix.holds.dto.IssueCompRequest;
import com.fairtix.inventory.domain.Seat;
import com.fairtix.inventory.infrastructure.SeatRepository;
import com.fairtix.organizations.application.OrganizationService;
import com.fairtix.support.PostgresIT;
import com.fairtix.tickets.domain.Ticket;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * The comp, hold, will-call and inventory endpoints have no {@code orgId} in their path:
 * the caller's permission is checked on the org in {@code X-Organization-Id}. A member of
 * org A who sends their own org must still not reach org B's events, holds or tickets.
 *
 * <p>Red on {@code 5214294}: every request below succeeded, because nothing compared the
 * event's organization with the org the permission check passed for.
 */
class HoldsCrossOrgIT extends PostgresIT {

  @Autowired private WebApplicationContext context;
  @Autowired private UserRepository userRepository;
  @Autowired private EventRepository eventRepository;
  @Autowired private SeatRepository seatRepository;
  @Autowired private OrganizationService organizationService;
  @Autowired private EventHoldService eventHoldService;
  @Autowired private CompService compService;
  @Autowired private JdbcTemplate jdbcTemplate;

  private MockMvc mockMvc;
  private User memberA;
  private UUID orgA;
  private UUID orgB;
  private Event eventA;
  private Event eventB;
  private Seat freeSeatB;
  private UUID holdB;
  private UUID willCallTicketB;

  @BeforeEach
  void setUp() {
    mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    memberA = newUser("owner-a@example.test");
    User ownerB = newUser("owner-b@example.test");
    orgA = organizationService.createOrganization("Org A", "a@example.test", memberA.getId()).getId();
    orgB = organizationService.createOrganization("Org B", "b@example.test", ownerB.getId()).getId();

    eventA = newEvent("A show", orgA);
    eventB = newEvent("B show", orgB);
    Seat heldSeatB = seatRepository.save(new Seat(eventB, "A", "1", "1", new BigDecimal("50.00")));
    Seat compSeatB = seatRepository.save(new Seat(eventB, "A", "1", "2", new BigDecimal("50.00")));
    freeSeatB = seatRepository.save(new Seat(eventB, "A", "1", "3", new BigDecimal("50.00")));

    holdB = eventHoldService.create(new CreateEventHoldRequest(
        eventB.getId(), List.of(heldSeatB.getId()), HoldCategory.HOUSE, null, null), ownerB.getId())
        .get(0).getId();
    Ticket comp = compService.issueComp(new IssueCompRequest(
        eventB.getId(), List.of(compSeatB.getId()), "B Guest", null, "press", true), ownerB.getId())
        .get(0);
    willCallTicketB = comp.getId();
  }

  @Test
  void willCallListOfAnotherOrgsEvent_isNotFound() throws Exception {
    mockMvc.perform(asMemberA(get("/api/organizer/will-call").param("eventId", id(eventB))))
        .andExpect(status().isNotFound());
  }

  @Test
  void willCallPrintOfAnotherOrgsEvent_isNotFound() throws Exception {
    mockMvc.perform(asMemberA(get("/api/organizer/will-call/print").param("eventId", id(eventB))))
        .andExpect(status().isNotFound());
  }

  @Test
  void claimingAnotherOrgsWillCallTicket_isNotFoundAndLeavesItUnclaimed() throws Exception {
    mockMvc.perform(asMemberA(post("/api/organizer/will-call/" + willCallTicketB + "/claim")))
        .andExpect(status().isNotFound());

    assertThat(jdbcTemplate.queryForObject(
        "SELECT will_call_claimed_at IS NULL FROM tickets WHERE id = ?", Boolean.class, willCallTicketB))
        .isTrue();
  }

  @Test
  void compListOfAnotherOrgsEvent_isNotFound() throws Exception {
    mockMvc.perform(asMemberA(get("/api/organizer/comps").param("eventId", id(eventB))))
        .andExpect(status().isNotFound());
  }

  @Test
  void issuingACompOnAnotherOrgsEvent_isNotFoundAndIssuesNothing() throws Exception {
    String body = """
        {"eventId":"%s","seatIds":["%s"],"recipientName":"Free","willCall":false}
        """.formatted(eventB.getId(), freeSeatB.getId());

    mockMvc.perform(asMemberA(post("/api/organizer/comps"))
            .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isNotFound());

    assertThat(seatStatus(freeSeatB)).isEqualTo("AVAILABLE");
  }

  @Test
  void holdListOfAnotherOrgsEvent_isNotFound() throws Exception {
    mockMvc.perform(asMemberA(get("/api/organizer/event-holds").param("eventId", id(eventB))))
        .andExpect(status().isNotFound());
  }

  @Test
  void creatingAHoldOnAnotherOrgsEvent_isNotFound() throws Exception {
    String body = """
        {"eventId":"%s","seatIds":["%s"],"category":"HOUSE"}
        """.formatted(eventB.getId(), freeSeatB.getId());

    mockMvc.perform(asMemberA(post("/api/organizer/event-holds"))
            .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isNotFound());

    assertThat(seatStatus(freeSeatB)).isEqualTo("AVAILABLE");
  }

  @Test
  void releasingAnotherOrgsHold_isNotFoundAndKeepsItActive() throws Exception {
    mockMvc.perform(asMemberA(delete("/api/organizer/event-holds/" + holdB)))
        .andExpect(status().isNotFound());

    assertThat(eventHoldService.listActive(eventB.getId(), null)).hasSize(1);
  }

  @Test
  void bulkReleaseOnAnotherOrgsEvent_isNotFoundAndKeepsHolds() throws Exception {
    mockMvc.perform(asMemberA(post("/api/organizer/event-holds/bulk-release")
            .param("eventId", id(eventB)).param("category", "HOUSE")))
        .andExpect(status().isNotFound());

    assertThat(eventHoldService.listActive(eventB.getId(), null)).hasSize(1);
  }

  @Test
  void convertingAnotherOrgsHold_isNotFound() throws Exception {
    mockMvc.perform(asMemberA(post("/api/organizer/event-holds/" + holdB + "/convert"))
            .contentType(MediaType.APPLICATION_JSON).content("{\"recipientName\":\"X\",\"willCall\":false}"))
        .andExpect(status().isNotFound());

    assertThat(eventHoldService.listActive(eventB.getId(), null)).hasSize(1);
  }

  @Test
  void inventoryOfAnotherOrgsEvent_isNotFound() throws Exception {
    mockMvc.perform(asMemberA(get("/api/organizer/events/" + eventB.getId() + "/inventory")))
        .andExpect(status().isNotFound());
  }

  @Test
  void ownOrgsEvent_isStillServed() throws Exception {
    mockMvc.perform(asMemberA(get("/api/organizer/will-call").param("eventId", id(eventA))))
        .andExpect(status().isOk());
    mockMvc.perform(asMemberA(get("/api/organizer/events/" + eventA.getId() + "/inventory")))
        .andExpect(status().isOk());
  }

  /** The header names org A while the path names org B: denied before the handler runs. */
  @Test
  void headerForOwnOrg_onAnotherOrgsPath_isForbidden() throws Exception {
    mockMvc.perform(asMemberA(get("/api/organizations/" + orgB + "/branding")))
        .andExpect(status().isForbidden());
  }

  /** Own org in both header and path, another org's event id: the page read is refused. */
  @Test
  void eventPageOfAnotherOrgsEvent_underOwnOrgPath_isNotFound() throws Exception {
    mockMvc.perform(asMemberA(get("/api/organizations/" + orgA + "/events/" + eventB.getId() + "/page")))
        .andExpect(status().isNotFound());
    mockMvc.perform(asMemberA(get("/api/organizations/" + orgA + "/events/" + eventA.getId() + "/page")))
        .andExpect(status().isOk());
  }

  private MockHttpServletRequestBuilder asMemberA(MockHttpServletRequestBuilder request) {
    return request.header("X-Organization-Id", orgA.toString())
        .with(WithMockPrincipal.user(memberA.getId(), memberA.getEmail()));
  }

  private Event newEvent(String title, UUID orgId) {
    Event event = new Event(title, null, Instant.now().plusSeconds(86400), (UUID) null);
    event.setOrganizationId(orgId);
    return eventRepository.save(event);
  }

  private String seatStatus(Seat seat) {
    return jdbcTemplate.queryForObject("SELECT status FROM seats WHERE id = ?", String.class, seat.getId());
  }

  private static String id(Event event) {
    return event.getId().toString();
  }

  private User newUser(String email) {
    User user = new User();
    user.setEmail(email);
    user.setPassword("$2a$10$dummyhashfortest");
    user.setEmailVerified(true);
    return userRepository.save(user);
  }
}
