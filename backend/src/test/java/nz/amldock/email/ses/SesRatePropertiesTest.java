package nz.amldock.email.ses;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** The sending rate is all configuration: a bigger quota or more instances is a property change. */
class SesRatePropertiesTest {

    private static SesRateProperties props(double rate, int instances, int reserve) {
        return new SesRateProperties(rate, instances, reserve, 3000, 50_000);
    }

    @Test
    void oneInstanceGetsTheWholeAccountRate() {
        SesRateProperties p = props(14, 1, 3);
        assertThat(p.perInstanceRate()).isEqualTo(14.0);
        assertThat(p.standardChunkSize()).isEqualTo(11);
    }

    @Test
    void instancesSplitTheAccountRateSoTogetherTheyNeverExceedIt() {
        assertThat(props(14, 2, 3).perInstanceRate()).isEqualTo(7.0);
        assertThat(props(14, 3, 3).perInstanceRate()).isCloseTo(4.67, within(0.01));
        assertThat(props(14, 2, 3).standardChunkSize()).isEqualTo(4);
        assertThat(props(14, 3, 3).standardChunkSize()).isEqualTo(1);
    }

    @Test
    void aRaisedQuotaGrowsTheRateAndTheChunksWithoutACodeChange() {
        SesRateProperties p = props(50, 1, 3);
        assertThat(p.perInstanceRate()).isEqualTo(50.0);
        assertThat(p.standardChunkSize()).isEqualTo(47);
        // Never past what one SendBulkEmail call accepts, however generous the quota.
        assertThat(props(500, 1, 3).standardChunkSize()).isEqualTo(SesBulkEmailSender.MAX_ENTRIES_PER_CALL);
    }

    @Test
    void aReserveThatLeavesOrdinaryMailNothingFailsStartup() {
        assertThatThrownBy(() -> props(14, 2, 7)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("urgent-reserve");
    }

    @Test
    void lessThanOneMessageASecondPerInstanceFailsStartup() {
        assertThatThrownBy(() -> props(14, 20, 0)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("instance-count");
    }

    @Test
    void nonsenseValuesFailStartup() {
        assertThatThrownBy(() -> props(0, 1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> props(14, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> props(14, 1, -1)).isInstanceOf(IllegalArgumentException.class);
    }
}
