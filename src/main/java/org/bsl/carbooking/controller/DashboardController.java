package org.bsl.carbooking.controller;
import org.springframework.context.annotation.Profile;

import org.bsl.carbooking.dto.Dtos.DashboardResponse;
import org.bsl.carbooking.service.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;

@Profile("legacy-room")
@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {
    private final DashboardService dashboard; private final AuthService auth;
    public DashboardController(DashboardService dashboard,AuthService auth){this.dashboard=dashboard;this.auth=auth;}
    @GetMapping("/summary") @PreAuthorize("hasAnyRole('ADMIN','ROOM_MANAGER')") public DashboardResponse summary(){return dashboard.summary(auth.current());}
}
