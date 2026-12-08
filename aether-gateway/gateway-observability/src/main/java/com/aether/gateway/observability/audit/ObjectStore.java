package com.aether.gateway.observability.audit;

import java.io.IOException;
import java.util.Map;

public interface ObjectStore {

    void put(String key, byte[] body, Map<String, String> metadata) throws IOException, InterruptedException;
}
