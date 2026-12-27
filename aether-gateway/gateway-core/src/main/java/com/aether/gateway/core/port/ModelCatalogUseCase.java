package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ModelInfo;

import java.util.List;

/** Lists the models a client can request, as served by GET /v1/models. */
public interface ModelCatalogUseCase {
    List<ModelInfo> listModels();
}
