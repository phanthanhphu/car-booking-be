package org.bsl.carbooking.car;

import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.bsl.carbooking.service.AuthService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/car-location-suggestions")
public class CarLocationSuggestionController {
    private final CarLocationSuggestionService service;
    private final AuthService auth;
    public CarLocationSuggestionController(CarLocationSuggestionService service,AuthService auth){this.service=service;this.auth=auth;}
    public record Submit(@NotBlank String kind,@NotBlank @Size(max=500) String note){}
    public record Resolve(@NotNull Long version,@NotBlank String decision,String locationId,@Size(max=500) String note){}
    @PostMapping public CarLocationSuggestion submit(@Valid @RequestBody Submit r){return service.submit(r.kind(),r.note(),auth.current());}
    @GetMapping public List<CarLocationSuggestion> pending(){return service.pending(auth.current());}
    @PostMapping("/{id}/resolve") public CarLocationSuggestion resolve(@PathVariable String id,@Valid @RequestBody Resolve r){return service.resolve(id,r.version(),r.decision(),r.locationId(),r.note(),auth.current());}
}
