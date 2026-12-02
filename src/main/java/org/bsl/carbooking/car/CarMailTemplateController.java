package org.bsl.carbooking.car;

import org.bsl.carbooking.mail.MailConfigService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/mail/car-templates")
@PreAuthorize("hasRole('ADMIN')")
public class CarMailTemplateController {
    private final CarMailTemplateService templates;
    private final MailConfigService config;
    private final String fallback;
    public CarMailTemplateController(CarMailTemplateService templates,MailConfigService config,@Value("${app.mail.base-url:}") String fallback){this.templates=templates;this.config=config;this.fallback=fallback;}
    private String root(){return config.bookingWebsiteUrl(fallback);}
    public record Draft(Map<String,String> fields){}
    @GetMapping public List<CarMailTemplateRenderer.Event> events(){return CarMailTemplateRenderer.EVENTS;}
    @GetMapping("/{event}") public CarMailTemplateService.Editor editor(@PathVariable String event){return templates.editor(event,root());}
    @PostMapping("/{event}/preview") public CarMailTemplateRenderer.Rendered preview(@PathVariable String event,@RequestBody Draft draft){return templates.preview(event,draft.fields(),root());}
    @PutMapping("/{event}") public CarMailTemplateService.Editor save(@PathVariable String event,@RequestBody Draft draft){return templates.save(event,draft.fields(),root());}
    @DeleteMapping("/{event}") public CarMailTemplateService.Editor reset(@PathVariable String event){return templates.reset(event,root());}
}
