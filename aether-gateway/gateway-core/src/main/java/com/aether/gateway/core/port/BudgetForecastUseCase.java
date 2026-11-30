package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.BudgetForecast;

import java.util.List;
import java.util.Optional;

public interface BudgetForecastUseCase {

    Optional<BudgetForecast> forecastFor(String keyId);

    List<BudgetForecast> forecastAll();
}
