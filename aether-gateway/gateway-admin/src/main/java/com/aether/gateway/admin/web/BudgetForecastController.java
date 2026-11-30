package com.aether.gateway.admin.web;

import com.aether.gateway.core.port.BudgetForecastUseCase;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.util.List;

@RestController
public class BudgetForecastController {

    private final BudgetForecastUseCase forecasts;
    private final Scheduler virtualThreadScheduler;

    public BudgetForecastController(BudgetForecastUseCase forecasts, Scheduler virtualThreadScheduler) {
        this.forecasts = forecasts;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/keys/{id}/forecast")
    public Mono<ResponseEntity<BudgetForecastDto>> forecastFor(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> forecasts.forecastFor(id)
                        .map(f -> ResponseEntity.ok(BudgetForecastDto.from(f)))
                        .orElseGet(() -> ResponseEntity.notFound().build()))
                .subscribeOn(virtualThreadScheduler);
    }

    @GetMapping("/admin/budget/forecast")
    public Mono<List<BudgetForecastDto>> forecastAll() {
        return Mono.fromCallable(() -> forecasts.forecastAll().stream().map(BudgetForecastDto::from).toList())
                .subscribeOn(virtualThreadScheduler);
    }
}
