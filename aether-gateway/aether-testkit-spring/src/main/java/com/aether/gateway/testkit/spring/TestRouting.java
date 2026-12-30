package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderDefinition;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.router.routing.AllowedProviderHosts;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.RoutingLoadOptions;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import com.aether.gateway.starter.AetherProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The application's routing file as the starter reads it, except that no
 * host is looked up and no key is asked for. The application gets this in
 * place of its own routing repository, and the providers it hands out are
 * out of reach.
 */
final class TestRouting extends RoutingPolicyRepository {

    private final StandIns standIns;
    private final Function<String, Optional<ProviderAdapter>> whileRecording;

    private TestRouting(Path file, StandIns standIns, RoutingLoadOptions options, Function<String, Optional<ProviderAdapter>> whileRecording) {
        super(file, provider -> new ProviderAdapterResolver(List.of(), standIns, noKeysAndNoFiles(), reference -> Optional.empty())
                .withApiKey(provider, null), options);
        this.standIns = standIns;
        this.whileRecording = whileRecording;
    }

    static TestRouting of(ApplicationContext context, Function<String, Optional<ProviderAdapter>> whileRecording) {
        AetherProperties settings = context.getBean(AetherProperties.class);
        String location = settings.routing().location();
        return new TestRouting(
                file(context.getResource(location), location),
                new StandIns(context.getBeanNamesForType(ProviderAdapterFactory.class).length > 0),
                RoutingLoadOptions.defaults()
                        .allowing(AllowedProviderHosts.of(settings.security().allowedProviderHosts()))
                        .resolvingPlaceholdersWith(name -> Optional.ofNullable(context.getEnvironment().getProperty(name)))
                        .allowingOnlyPlaceholders(settings.security().allowedRoutingPlaceholders())
                        .withoutResolvingHosts()
                        .reportingWarningsTo(warning -> {
                        }),
                whileRecording);
    }

    /** The providers of the file, in no particular order. */
    List<ProviderDefinition> providers() {
        return List.copyOf(standIns.named.values());
    }

    @Override
    public Optional<ProviderAdapter> adapterFor(String providerName) {
        Supplier<Optional<ProviderAdapter>> real = () -> whileRecording.apply(providerName);
        return super.adapterFor(providerName).map(standIn -> new OutOfReachProvider(providerName, real));
    }

    private static ProviderAdapterContext noKeysAndNoFiles() {
        return new ProviderAdapterContext(Map.of(), Path.of(""), Clock.systemUTC(), (description, url) -> {
        });
    }

    private static Path file(Resource resource, String location) {
        if (!resource.exists()) {
            throw new IllegalStateException("@AetherSpringTest puts its mocks behind the providers of the application's routing file, and there is none at "
                    + location + ". Set aether.routing.location, or add the file.");
        }
        try {
            return resource.isFile() ? resource.getFile().toPath() : copyOf(resource);
        } catch (IOException unreadable) {
            throw new UncheckedIOException("The routing file at " + location + " cannot be read", unreadable);
        }
    }

    private static Path copyOf(Resource resource) throws IOException {
        Path copy = Files.createTempFile("aether-testkit-", ".yaml");
        copy.toFile().deleteOnExit();
        try (InputStream content = resource.getInputStream()) {
            Files.copy(content, copy, StandardCopyOption.REPLACE_EXISTING);
        }
        return copy;
    }

    /** Takes the place of the providers of the file, whatever their type, and remembers what the file says about each. */
    private static final class StandIns implements ProviderAdapterFactory {

        private final boolean applicationHasItsOwnTypes;
        private final Map<String, ProviderDefinition> named = new LinkedHashMap<>();

        private StandIns(boolean applicationHasItsOwnTypes) {
            this.applicationHasItsOwnTypes = applicationHasItsOwnTypes;
        }

        @Override
        public Optional<ProviderAdapter> create(ProviderDefinition provider, ProviderAdapterContext context) {
            if (!BuiltInProviderTypes.contains(provider.type()) && !applicationHasItsOwnTypes) {
                return Optional.empty();
            }
            named.put(provider.name(), provider);
            return Optional.of(new OutOfReachProvider(provider.name(), Optional::empty));
        }
    }
}
