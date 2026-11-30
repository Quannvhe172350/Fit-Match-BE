package com.fitmatch.controller;

import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.dto.ticket.GroupClassRequest;
import com.fitmatch.dto.ticket.MarketplaceTicketTypeResponse;
import com.fitmatch.service.GroupClassService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.LocalDate;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class GroupClassController {
    private final GroupClassService classes;

    @GetMapping("/marketplace/catalog")
    public ApiResponse<PageResponse<MarketplaceTicketTypeResponse>> publicCatalog(
            @RequestParam(required = false) GroupClassService.CatalogKind kind,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String district,
            @RequestParam(required = false) @Positive Long branchId,
            @RequestParam(required = false) BigDecimal minPrice,
            @RequestParam(required = false) BigDecimal maxPrice,
            @PageableDefault(size = 12) Pageable pageable) {
        return ApiResponse.success(PageResponse.of(
                classes.publicCatalog(kind, keyword, city, district, branchId, minPrice, maxPrice, pageable)));
    }

    @GetMapping("/marketplace/catalog/group-branches")
    public ApiResponse<java.util.List<com.fitmatch.repository.TicketTypeRepository.CatalogBranch>> groupCatalogBranches(
            @RequestParam(required = false) String city, @RequestParam(required = false) String district) {
        return ApiResponse.success(classes.publicCatalogBranches(city, district));
    }

    @GetMapping("/marketplace/gyms/{gymId}/group-classes")
    public ApiResponse<java.util.List<com.fitmatch.dto.ticket.GroupClassResponse>> publicList(@PathVariable Long gymId) {
        return ApiResponse.success(classes.publicClasses(gymId));
    }

    @GetMapping("/gym/group-classes")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<java.util.List<com.fitmatch.dto.ticket.GroupClassResponse>> gymList(
            Principal user, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return ApiResponse.success(classes.gymClasses(user.getName(), from, to));
    }

    @PostMapping("/gym/group-classes")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<com.fitmatch.dto.ticket.GroupClassResponse> create(
            Principal user, @Valid @RequestBody GroupClassRequest request) {
        return ApiResponse.success(classes.create(user.getName(), request));
    }

    @PutMapping("/gym/group-classes/{id}")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<com.fitmatch.dto.ticket.GroupClassResponse> update(
            Principal user, @PathVariable Long id, @Valid @RequestBody GroupClassRequest request) {
        return ApiResponse.success(classes.update(user.getName(), id, request));
    }

    @DeleteMapping("/gym/group-classes/{id}")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<Void> delete(Principal user, @PathVariable Long id) {
        classes.delete(user.getName(), id);
        return ApiResponse.success("Group ticket deleted", null);
    }

    @PostMapping("/gym/group-classes/{id}/close")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<com.fitmatch.dto.ticket.GroupClassResponse> close(Principal user, @PathVariable Long id) {
        return ApiResponse.success(classes.close(user.getName(), id));
    }

    @PostMapping("/gym/group-classes/{id}/cancel")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<com.fitmatch.dto.ticket.GroupClassResponse> cancel(Principal user, @PathVariable Long id) {
        return ApiResponse.success(classes.cancel(user.getName(), id));
    }

    @GetMapping("/gym/group-classes/{id}/roster")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<java.util.List<com.fitmatch.dto.ticket.TrainingSessionResponse>> gymRoster(
            Principal user, @PathVariable Long id) {
        return ApiResponse.success(classes.roster(user.getName(), id, false));
    }

    @GetMapping("/pt/group-classes")
    @PreAuthorize("hasRole('PT')")
    public ApiResponse<java.util.List<com.fitmatch.dto.ticket.GroupClassResponse>> trainerList(
            Principal user, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        return ApiResponse.success(classes.trainerClasses(user.getName(), from, to));
    }

    @GetMapping("/pt/group-classes/{id}/roster")
    @PreAuthorize("hasRole('PT')")
    public ApiResponse<java.util.List<com.fitmatch.dto.ticket.TrainingSessionResponse>> trainerRoster(
            Principal user, @PathVariable Long id) {
        return ApiResponse.success(classes.roster(user.getName(), id, true));
    }

    @PostMapping("/group-classes/{id}/checkout")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<com.fitmatch.dto.ticket.TicketPurchaseResponse> checkout(Principal user, @PathVariable Long id) {
        return ApiResponse.success(classes.checkout(user.getName(), id));
    }

    @GetMapping("/sessions/{id}/group-class-alternatives")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<java.util.List<com.fitmatch.dto.ticket.GroupClassResponse>> alternatives(
            Principal user, @PathVariable Long id) {
        return ApiResponse.success(classes.alternatives(user.getName(), id));
    }

    @PutMapping("/sessions/{id}/group-class")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<com.fitmatch.dto.ticket.TrainingSessionResponse> transfer(
            Principal user, @PathVariable Long id, @Valid @RequestBody TransferRequest request) {
        return ApiResponse.success(classes.transfer(user.getName(), id, request.groupClassId()));
    }

    public record TransferRequest(@NotNull @Positive Long groupClassId) {}
}
