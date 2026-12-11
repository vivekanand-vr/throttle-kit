package dev.throttlekit.limiter.simulate;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Simulator traffic shapes")
class SimulatorOffsetsTest {

    @Test
    void uniformIsEvenlySpaced() {
        assertThat(Simulator.offsets(4, 1_000, TrafficShape.UNIFORM, 60_000)).containsExactly(0, 250, 500, 750);
    }

    @Test
    void burstStartIsAllAtZero() {
        assertThat(Simulator.offsets(3, 1_000, TrafficShape.BURST_START, 60_000)).containsOnly(0);
    }

    @Test
    void boundaryAttackStraddlesTheMiddle() {
        long[] t = Simulator.offsets(20, 10_000, TrafficShape.BOUNDARY_ATTACK, 60_000);
        assertThat(t).hasSize(20);
        assertThat(java.util.Arrays.stream(t).limit(10)).allMatch(x -> x < 5_000 && x >= 4_500);
        assertThat(java.util.Arrays.stream(t).skip(10)).allMatch(x -> x >= 5_000 && x < 5_500);
    }

    @Test
    void randomIsSortedReproducibleAndInRange() {
        long[] a = Simulator.offsets(100, 5_000, TrafficShape.RANDOM, 60_000);
        assertThat(a).isSorted();
        assertThat(java.util.Arrays.stream(a).allMatch(x -> x >= 0 && x < 5_000)).isTrue();
        assertThat(Simulator.offsets(100, 5_000, TrafficShape.RANDOM, 60_000)).containsExactly(a);
    }
}
