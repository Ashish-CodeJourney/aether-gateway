package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.port.CostModelPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A request that was priced when the gateway looked prices up by the
 * serving provider's name must not lose its price now that it looks them up
 * by the serving model: budgets would stop counting it. Every route of up to
 * three members over two providers and three models is tried, with every
 * alias and every set of prices.
 */
class ServingModelTest {

    private static final List<String> MODELS = List.of("m1", "m2", "m3");
    private static final List<String> ALIASES = List.of("m1", "m2", "alias");
    private static final List<ChainMember> MEMBERS = List.of("p", "q").stream()
            .flatMap(provider -> MODELS.stream().map(model -> new ChainMember(provider, model, null))).toList();
    /** Each priced name has its own amount, so a price says which name it came from. */
    private static final List<String> PRICED_NAMES = List.of("m1", "m2", "m3", "alias");

    private record Case(List<ChainMember> chain, ChainMember served, String alias, List<String> priced) {

        CostModelPort prices() {
            return (provider, model) -> priced.contains(model)
                    ? Optional.of(new ModelPricing(provider, model, new BigDecimal(PRICED_NAMES.indexOf(model) + 1), BigDecimal.ONE))
                    : Optional.empty();
        }

        ChainMember firstOfTheProvider() {
            return chain.stream().filter(member -> member.provider().equals(served.provider())).findFirst().orElseThrow();
        }

        /** As it was: the first member with the serving provider's name, then the alias. */
        Optional<String> pricedBefore() {
            return prices().pricingFor(served.provider(), firstOfTheProvider().model())
                    .or(() -> prices().pricingFor(served.provider(), alias)).map(ModelPricing::model);
        }

        Optional<String> pricedNow() {
            Optional<RouteConfig> route = Optional.of(new RouteConfig(alias, chain));
            return new ServingModel(served.provider(), served.model()).on(route).pricing(prices(), alias, route).map(ModelPricing::model);
        }

        /** The price it had was that of another of this provider's models on the route. */
        boolean hadTheWrongModelsPrice() {
            return pricedBefore().filter(name -> !name.equals(served.model())).filter(name -> chain.stream()
                    .anyMatch(member -> member.provider().equals(served.provider()) && member.model().equals(name))).isPresent();
        }
    }

    private static List<List<ChainMember>> chains() {
        return IntStream.range(0, 6).boxed().flatMap(a -> IntStream.range(0, 6).boxed().flatMap(b -> IntStream.range(0, 6).boxed()
                .map(c -> List.of(MEMBERS.get(a), MEMBERS.get(b), MEMBERS.get(c)).stream().distinct().toList()))).distinct().toList();
    }

    private static List<Case> cases() {
        return chains().stream().flatMap(chain -> chain.stream().flatMap(served -> ALIASES.stream().flatMap(alias ->
                IntStream.range(0, 16).mapToObj(set -> new Case(chain, served, alias,
                        IntStream.range(0, 4).filter(bit -> (set >> bit & 1) == 1).mapToObj(PRICED_NAMES::get).toList()))))).toList();
    }

    @Test
    void noRequestLosesItsPriceUnlessItWasThePriceOfAnotherModelOfTheSameProvider() {
        assertThat(cases()).filteredOn(one -> one.pricedBefore().isPresent() && one.pricedNow().isEmpty())
                .isNotEmpty()
                .allMatch(Case::hadTheWrongModelsPrice);
    }

    @Test
    void aRouteThatNamesEachProviderOnceIsPricedExactlyAsBefore() {
        assertThat(cases()).filteredOn(one -> one.chain().stream().map(ChainMember::provider).distinct().count() == one.chain().size())
                .isNotEmpty()
                .allSatisfy(one -> assertThat(one.pricedNow()).isEqualTo(one.pricedBefore()));
    }

    @Test
    void noRequestGetsThePriceOfAnotherModelOfTheSameProvider() {
        assertThat(cases()).filteredOn(one -> one.pricedNow().isPresent()).allSatisfy(one -> assertThat(one.pricedNow().orElseThrow())
                .satisfiesAnyOf(name -> assertThat(name).isEqualTo(one.served().model()),
                        name -> assertThat(one.chain()).noneMatch(member ->
                                member.provider().equals(one.served().provider()) && member.model().equals(name))));
    }
}
