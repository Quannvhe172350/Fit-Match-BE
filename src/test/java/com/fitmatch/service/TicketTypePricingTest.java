package com.fitmatch.service;

import com.fitmatch.common.enums.CatalogStatus;
import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.dto.ticket.TicketTypeRequest;
import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.TicketType;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.GymBranchRepository;
import com.fitmatch.repository.TicketTypeRepository;
import com.fitmatch.service.impl.TicketTypeServiceImpl;
import com.fitmatch.service.support.GymPricingPolicy;
import com.fitmatch.service.support.GymProfileResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TicketTypePricingTest {
    @Mock private TicketTypeRepository tickets;
    @Mock private com.fitmatch.repository.TrainingSessionRepository sessions;
    @Mock private GymBranchRepository branches;
    @Mock private com.fitmatch.repository.GymShiftRepository shifts;
    @Mock private GymProfileResolver gyms;
    @Mock private SystemConfigService configs;
    private TicketTypeServiceImpl service;
    private final GymProfile gym = GymProfile.builder().id(1L).build();

    @BeforeEach
    void setUp() {
        service = new TicketTypeServiceImpl(tickets, branches, gyms, new GymPricingPolicy(configs), sessions, shifts);
        lenient().when(configs.findLong(GymPricingPolicy.MAX_TICKET_PRICE_KEY)).thenReturn(1_000_000L);
        lenient().when(configs.findLong(GymPricingPolicy.MAX_PT_SURCHARGE_KEY)).thenReturn(200_000L);
    }

    private TicketTypeRequest request(String price, String pt) {
        return TicketTypeRequest.builder().name("Gói tập").kind(TicketKind.PACKAGE).dayCount(10).minutesPerDay(60)
                .price(new BigDecimal(price)).ptSurchargePerDay(new BigDecimal(pt))
                .branchIds(List.of(2L)).build();
    }

    private TicketType existing(String price, String pt) {
        var type = TicketType.builder().id(3L).gymProfile(gym).name("Tên cũ")
                .kind(TicketKind.DAY).dayCount(1).status(CatalogStatus.HIDDEN).active(false)
                .price(new BigDecimal(price)).ptSurchargePerDay(new BigDecimal(pt)).build();
        return type;
    }

    @ParameterizedTest
    @CsvSource({"1000001, 0", "1000000, 200001"})
    void createRejectsEitherPriceAboveItsCap(String price, String pt) {
        when(gyms.requireApprovedGym("gym")).thenReturn(gym);
        assertThatThrownBy(() -> service.create("gym", request(price, pt))).isInstanceOf(BusinessException.class);
        verify(tickets, never()).save(any());
    }

    @Test
    void packagePriceIsForWholePackageAndPtCapIsPerDay() {
        when(gyms.requireApprovedGym("gym")).thenReturn(gym);
        when(branches.findById(2L)).thenReturn(Optional.of(GymBranch.builder().id(2L).gymProfile(gym).active(true).build()));
        when(tickets.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(shifts.existsByGymBranch_IdAndActiveTrueAndSlotMinutes(2L, 60)).thenReturn(true);
        var result = service.create("gym", request("1000000", "200000"));
        assertThat(result.getPrice()).isEqualByComparingTo("1000000");
        assertThat(result.getPriceWithPt()).isEqualByComparingTo("3000000");
    }

    @ParameterizedTest
    @CsvSource({"1000001, 0", "1000000, 200001"})
    void updateRejectsBeforeMutatingExistingTicket(String price, String pt) {
        var type = existing("500000", "100000");
        when(tickets.findByIdAndGymProfile_User_Username(3L, "gym")).thenReturn(Optional.of(type));
        assertThatThrownBy(() -> service.update("gym", 3L, request(price, pt))).isInstanceOf(BusinessException.class);
        assertThat(type.getName()).isEqualTo("Tên cũ");
        assertThat(type.getPrice()).isEqualByComparingTo("500000");
        verify(tickets, never()).save(any());
    }

    @ParameterizedTest
    @CsvSource({"1000001, 0", "1000000, 200001"})
    void oldPricesCannotBeRepublishedAboveNewLimits(String price, String pt) {
        var type = existing(price, pt);
        when(tickets.lockOwned(3L, "gym")).thenReturn(Optional.of(type));
        assertThatThrownBy(() -> service.updateCatalogStatus("gym", 3L, CatalogStatus.PUBLISHED))
                .isInstanceOf(BusinessException.class);
        assertThat(type.getStatus()).isEqualTo(CatalogStatus.HIDDEN);
        verify(tickets, never()).save(any());
    }

    @Test
    void aboveLimitTicketsCanStillBeArchived() {
        when(tickets.lockOwned(3L, "gym")).thenReturn(Optional.of(existing("2000000", "300000")));
        when(tickets.save(any())).thenAnswer(inv -> inv.getArgument(0));
        assertThat(service.updateCatalogStatus("gym", 3L, CatalogStatus.ARCHIVED).getStatus())
                .isEqualTo(CatalogStatus.ARCHIVED);
    }

    @Test
    void cannotHideOrArchiveWhenScheduledBookingsExist() {
        var type = existing("500000", "100000");
        type.setStatus(CatalogStatus.PUBLISHED);
        when(tickets.lockOwned(3L, "gym")).thenReturn(Optional.of(type));
        when(sessions.existsByTicket_TicketType_IdAndStatus(3L, com.fitmatch.common.enums.SessionStatus.SCHEDULED))
                .thenReturn(true);

        assertThatThrownBy(() -> service.deactivate("gym", 3L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.updateCatalogStatus("gym", 3L, CatalogStatus.ARCHIVED))
                .isInstanceOf(BusinessException.class);
        assertThat(type.getStatus()).isEqualTo(CatalogStatus.PUBLISHED);
        verify(tickets, never()).save(any());
    }
}
