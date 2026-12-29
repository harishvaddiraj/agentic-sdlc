package com.example.shortener.safety;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

class DestinationPolicyTest {
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final DestinationPolicy policy = new DestinationPolicy(new SafetyProperties(List.of("Bad.example.")), meters);

    @Test
    void blocksTheDomainAndItsSubdomainsOnly() {
        for (String url : List.of("https://bad.example", "https://a.b.BAD.example/x", "https://bad.example./x")) {
            assertThatThrownBy(() -> policy.requireAllowed(url)).isInstanceOf(BlockedDestinationException.class);
        }
        for (String url : List.of("https://notbad.example", "https://bad.example.org", "https://good.example/bad.example")) {
            assertThatCode(() -> policy.requireAllowed(url)).doesNotThrowAnyException();
        }
        assertThat(meters.counter("shortener.destinations.refused").count()).isEqualTo(3);
    }
}
