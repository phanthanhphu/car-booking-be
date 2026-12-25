package org.bsl.carbooking.car;
import jakarta.validation.Valid;
import org.bsl.carbooking.car.CarDtos.*;
import org.bsl.carbooking.service.AuthService;
import org.springframework.web.bind.annotation.*;
import java.util.List;
@RestController
@RequestMapping("/api/car-resources")
public class CarResourceController {
  private final CarBookingService service;private final AuthService auth;
  public CarResourceController(CarBookingService s,AuthService a){service=s;auth=a;}
  @GetMapping("/vehicles") public List<Vehicle> vehicles(){return service.listVehicles(auth.current());}
  @GetMapping("/vehicles/{id}/photo") public CarBookingService.VehiclePhoto vehiclePhoto(@PathVariable String id){return service.vehiclePhoto(id,auth.current());}
  @PostMapping("/vehicles") public Vehicle createVehicle(@Valid @RequestBody VehicleRequest r){return service.saveVehicle(null,r,auth.current());}
  @PutMapping("/vehicles/{id}") public Vehicle updateVehicle(@PathVariable String id,@Valid @RequestBody VehicleRequest r){return service.saveVehicle(id,r,auth.current());}
  @DeleteMapping("/vehicles/{id}") public void deleteVehicle(@PathVariable String id){service.deleteVehicle(id,auth.current());}
  @GetMapping("/drivers") public List<Driver> drivers(){return service.listDrivers(auth.current());}
  @GetMapping("/drivers/{id}/photo") public CarBookingService.DriverPhoto driverPhoto(@PathVariable String id){return service.driverPhoto(id,auth.current());}
  @PostMapping("/drivers") public Driver createDriver(@Valid @RequestBody DriverRequest r){return service.saveDriver(null,r,auth.current());}
  @PutMapping("/drivers/{id}") public Driver updateDriver(@PathVariable String id,@Valid @RequestBody DriverRequest r){return service.saveDriver(id,r,auth.current());}
  @DeleteMapping("/drivers/{id}") public void deleteDriver(@PathVariable String id){service.deleteDriver(id,auth.current());}
  @PostMapping("/drivers/{id}/leaves") public Driver addDriverLeave(@PathVariable String id,@Valid @RequestBody CarBookingService.DriverLeaveRequest r){return service.addDriverLeave(id,r,auth.current());}
  @DeleteMapping("/drivers/{id}/leaves/{leaveId}") public Driver removeDriverLeave(@PathVariable String id,@PathVariable String leaveId){return service.removeDriverLeave(id,leaveId,auth.current());}
}
