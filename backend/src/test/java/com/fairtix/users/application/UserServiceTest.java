package com.fairtix.users.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.auth.infrastructure.RefreshTokenRepository;
import com.fairtix.inventory.domain.HoldStatus;
import com.fairtix.inventory.domain.Seat;
import com.fairtix.inventory.domain.SeatHold;
import com.fairtix.inventory.domain.SeatStatus;
import com.fairtix.inventory.infrastructure.SeatHoldRepository;
import com.fairtix.inventory.infrastructure.SeatRepository;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserServiceTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID ADMIN_ID = UUID.randomUUID();

    private UserRepository userRepository;
    private SeatHoldRepository seatHoldRepository;
    private SeatRepository seatRepository;
    private AuditService auditService;
    private RefreshTokenRepository refreshTokenRepository;
    private UserService userService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        seatHoldRepository = mock(SeatHoldRepository.class);
        seatRepository = mock(SeatRepository.class);
        auditService = mock(AuditService.class);
        refreshTokenRepository = mock(RefreshTokenRepository.class);
        userService = new UserService(userRepository, seatHoldRepository, seatRepository,
                auditService, refreshTokenRepository);
        when(seatHoldRepository.findAllByOwnerIdAndStatus(any(), any())).thenReturn(List.of());
    }

    private User user(UUID id) {
        User u = new User();
        u.setId(id);
        u.setEmail("user@example.com");
        u.setPassword("hashed-password");
        return u;
    }

    private SeatHold hold(SeatStatus seatStatus, HoldStatus holdStatus) {
        Seat seat = new Seat(null, "A", "1", "1", BigDecimal.TEN);
        seat.setStatus(seatStatus);
        SeatHold hold = new SeatHold(seat, USER_ID, Instant.now().plusSeconds(300));
        hold.setStatus(holdStatus);
        return hold;
    }

    @Test
    void deleteAccount_releasesActiveHoldsAndFreesSeats() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user(USER_ID)));
        SeatHold active = hold(SeatStatus.HELD, HoldStatus.ACTIVE);
        when(seatHoldRepository.findAllByOwnerIdAndStatus(USER_ID, HoldStatus.ACTIVE))
                .thenReturn(List.of(active));

        userService.deleteAccount(USER_ID);

        assertThat(active.getStatus()).isEqualTo(HoldStatus.RELEASED);
        assertThat(active.getSeat().getStatus()).isEqualTo(SeatStatus.AVAILABLE);
        verify(seatRepository).save(active.getSeat());
        verify(seatHoldRepository).saveAll(List.of(active));
    }

    @Test
    void deleteAccount_confirmedHold_keepsSoldSeatAndFreesNonSoldSeat() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user(USER_ID)));
        SeatHold soldHold = hold(SeatStatus.SOLD, HoldStatus.CONFIRMED);
        SeatHold heldHold = hold(SeatStatus.HELD, HoldStatus.CONFIRMED);
        when(seatHoldRepository.findAllByOwnerIdAndStatus(USER_ID, HoldStatus.CONFIRMED))
                .thenReturn(List.of(soldHold, heldHold));

        userService.deleteAccount(USER_ID);

        assertThat(soldHold.getStatus()).isEqualTo(HoldStatus.RELEASED);
        assertThat(soldHold.getSeat().getStatus()).isEqualTo(SeatStatus.SOLD);
        assertThat(heldHold.getStatus()).isEqualTo(HoldStatus.RELEASED);
        assertThat(heldHold.getSeat().getStatus()).isEqualTo(SeatStatus.AVAILABLE);
        verify(seatRepository, never()).save(soldHold.getSeat());
        verify(seatRepository).save(heldHold.getSeat());
    }

    @Test
    void deleteAccount_anonymisesUserAndDeletesRefreshTokens() {
        User user = user(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        userService.deleteAccount(USER_ID);

        assertThat(user.getEmail()).isEqualTo("deleted_" + USER_ID + "@fairtix.local");
        assertThat(user.getPassword()).isEqualTo("DELETED");
        assertThat(user.getDeletedAt()).isNotNull();
        verify(userRepository).save(user);
        verify(refreshTokenRepository).deleteAllByUserId(USER_ID);
        verify(auditService).logInCurrentTransaction(USER_ID, "USER_DELETED", "USER", USER_ID, null);
    }

    @Test
    void deleteAccount_alreadyDeleted_throws404AndReleasesNothing() {
        User user = user(USER_ID);
        user.setDeletedAt(Instant.now());
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> userService.deleteAccount(USER_ID))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        verifyNoInteractions(seatHoldRepository, seatRepository, refreshTokenRepository, auditService);
        verify(userRepository, never()).save(any());
    }

    @Test
    void deleteAccount_unknownUser_throws404AndReleasesNothing() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userService.deleteAccount(USER_ID))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        verifyNoInteractions(seatHoldRepository, seatRepository, refreshTokenRepository, auditService);
    }

    @Test
    void adminDeleteAccount_selfDelete_throws400AndTouchesNoRepository() {
        assertThatThrownBy(() -> userService.adminDeleteAccount(ADMIN_ID, ADMIN_ID))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        verifyNoInteractions(userRepository, seatHoldRepository, seatRepository,
                refreshTokenRepository, auditService);
    }

    @Test
    void adminDeleteAccount_otherUser_anonymisesAndAudits() {
        User target = user(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));

        userService.adminDeleteAccount(ADMIN_ID, USER_ID);

        assertThat(target.getPassword()).isEqualTo("DELETED");
        assertThat(target.getDeletedAt()).isNotNull();
        verify(refreshTokenRepository).deleteAllByUserId(USER_ID);
        verify(auditService).logInCurrentTransaction(ADMIN_ID, "ADMIN_USER_DELETED", "USER",
                USER_ID, null);
    }
}
