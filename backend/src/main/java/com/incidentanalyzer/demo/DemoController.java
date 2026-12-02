package com.incidentanalyzer.demo;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Demo controls: background traffic and scripted outage scenarios (ENGINEER/ADMIN for changes). */
@RestController
@RequestMapping("/api/v1/demo")
public class DemoController {

    public record TrafficRequest(boolean enabled) {}

    private final DemoService demo;

    public DemoController(DemoService demo) {
        this.demo = demo;
    }

    @GetMapping
    public Map<String, Object> status() {
        return demo.status();
    }

    @PutMapping("/traffic")
    public Map<String, Object> traffic(@RequestBody TrafficRequest req) {
        demo.setTraffic(req.enabled());
        return demo.status();
    }

    @PostMapping("/scenarios/{id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DemoService.Scenario start(@PathVariable String id) {
        return demo.start(id);
    }
}
