package com.aether.gateway.testkit.cassette;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

final class InMemoryCassetteStore implements CassetteStore {

    private final Map<String, String> cassettes = new ConcurrentHashMap<>();

    @Override
    public Optional<String> read(String name) {
        return Optional.ofNullable(cassettes.get(CassetteNames.requireValid(name)));
    }

    @Override
    public void write(String name, String content) {
        cassettes.put(CassetteNames.requireValid(name), content);
    }

    @Override
    public String locate(String name) {
        return name + " (in memory)";
    }
}
