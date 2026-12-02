package org.bsl.carbooking.car;
import jakarta.validation.Valid;
import java.util.List;
import org.bsl.carbooking.service.AuthService;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/car-schedules")
public class RecurringScheduleController {
    private final RecurringScheduleService service;private final AuthService auth;
    public RecurringScheduleController(RecurringScheduleService s,AuthService a){service=s;auth=a;}
    @GetMapping public List<RecurringSchedule> list(){return service.list(auth.current());}
    @GetMapping("/people") public List<RecurringScheduleService.Person> people(){return service.people(auth.current());}
    @GetMapping("/{id}/occurrences") public List<CarBooking> occurrences(@PathVariable String id){return service.occurrences(id,auth.current());}
    @GetMapping("/{id}/history") public List<CarAuditEvent> history(@PathVariable String id){return service.history(id,auth.current());}
    @PatchMapping("/{id}/resources") public RecurringScheduleService.ResourceChangeResult resources(@PathVariable String id,@Valid @RequestBody RecurringScheduleService.ResourceChange r){return service.change(id,r,auth.current());}
    @PostMapping public RecurringSchedule create(@Valid @RequestBody RecurringScheduleService.Request r){return service.save(null,r,auth.current());}
    @PutMapping("/{id}") public RecurringSchedule update(@PathVariable String id,@Valid @RequestBody RecurringScheduleService.Request r){return service.save(id,r,auth.current());}
    @PatchMapping("/{id}/email") public RecurringSchedule email(@PathVariable String id,@Valid @RequestBody RecurringScheduleService.Toggle r){return service.toggle(id,r,true,auth.current());}
    @DeleteMapping("/{id}") public RecurringSchedule delete(@PathVariable String id,@RequestParam(name="version",required=false) Long version){return service.delete(id,version,auth.current());}
    @PatchMapping("/{id}/active") public RecurringSchedule active(@PathVariable String id,@Valid @RequestBody RecurringScheduleService.Toggle r){return service.toggle(id,r,false,auth.current());}
}
