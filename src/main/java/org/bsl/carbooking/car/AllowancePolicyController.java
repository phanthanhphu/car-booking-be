package org.bsl.carbooking.car;

import jakarta.validation.Valid;
import java.util.List;
import org.bsl.carbooking.service.AuthService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/car-allowance-policies")
public class AllowancePolicyController {
  private final AllowancePolicyService service;
  private final AuthService auth;

  public AllowancePolicyController(AllowancePolicyService service, AuthService auth) {
    this.service = service;
    this.auth = auth;
  }

  @GetMapping
  public List<AllowancePolicy> list() {
    return service.list(auth.current());
  }

  @PostMapping
  public AllowancePolicy create(@Valid @RequestBody AllowancePolicyService.PolicyRequest req) {
    return service.save(null, req, auth.current());
  }

  @PutMapping("/{id}")
  public AllowancePolicy update(@PathVariable String id, @Valid @RequestBody AllowancePolicyService.PolicyRequest req) {
    return service.save(id, req, auth.current());
  }

  @DeleteMapping("/{id}")
  public void delete(@PathVariable String id) {
    service.delete(id, auth.current());
  }
}
