package org.bsl.carbooking.car;
import jakarta.validation.Valid;
import org.bsl.carbooking.car.CarDtos.LocationRequest;
import org.bsl.carbooking.car.CarDtos.LocationMoveRequest;
import org.bsl.carbooking.service.AuthService;
import org.springframework.web.bind.annotation.*;
import java.util.List;
@RestController
@RequestMapping("/api/car-locations")
public class CarLocationController {
  private final CarLocationService service;private final AuthService auth;
  public CarLocationController(CarLocationService service,AuthService auth){this.service=service;this.auth=auth;}
  @GetMapping public List<CarLocation> list(@RequestParam(defaultValue="false") boolean all){return service.list(all,auth.current());}
  @PostMapping public CarLocation create(@Valid @RequestBody LocationRequest req){return service.save(null,req,auth.current());}
  @PutMapping("/{id}") public CarLocation update(@PathVariable String id,@Valid @RequestBody LocationRequest req){return service.save(id,req,auth.current());}
  @PostMapping("/{id}/move") public List<CarLocation> move(@PathVariable String id,@Valid @RequestBody LocationMoveRequest req){return service.move(id,req,auth.current());}
}
