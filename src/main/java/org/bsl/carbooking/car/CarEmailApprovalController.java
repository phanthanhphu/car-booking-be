package org.bsl.carbooking.car;

import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.User;
import org.bsl.carbooking.service.AuthService;
import org.springframework.web.bind.annotation.*;

/** All endpoints remain authenticated by the existing JWT filter. GET/navigation never decides a request. */
@RestController
@RequestMapping("/api/car-bookings/email-approval")
public class CarEmailApprovalController {
    private final CarBookingService service;
    private final AuthService auth;
    private final CarApprovalLink links;
    public CarEmailApprovalController(CarBookingService service,AuthService auth,CarApprovalLink links){this.service=service;this.auth=auth;this.links=links;}
    public record LinkRequest(String token) {}
    public record LinkReview(CarBooking booking,String action) {}
    public record Decision(String token,Long version,String reason) {}
    @PostMapping("/review") public LinkReview review(@RequestBody LinkRequest request){
        User actor=auth.current();var claims=links.verify(request.token(),actor.getEmail());
        return new LinkReview(service.emailReview(claims.bookingId(),actor),claims.action());
    }
    @PostMapping("/decision") public CarBooking decide(@RequestBody Decision request){
        User actor=auth.current();var claims=links.verify(request.token(),actor.getEmail());
        if(request.version()==null)throw AppException.badRequest("STALE_BOOKING","Refresh the request before confirming.");
        return service.emailDecision(claims.bookingId(),claims.action(),request.reason(),request.version(),actor);
    }
}
