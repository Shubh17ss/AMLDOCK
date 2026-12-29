package nz.amldock.auth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Which addresses the OTP limits treat as one requester. */
class RequesterKeyTest {

    @Test
    void anIpv4AddressStandsForItself() {
        assertThat(RequesterKey.of("203.0.113.9")).isEqualTo("203.0.113.9");
        assertThat(RequesterKey.of("203.0.113.10")).isNotEqualTo(RequesterKey.of("203.0.113.9"));
    }

    @Test
    void addressesInOneIpv6SlashSixtyFourAreOneRequester() {
        String key = RequesterKey.of("2001:db8:1:2:aaaa::1");
        assertThat(key).isEqualTo("2001:db8:1:2::/64");
        assertThat(RequesterKey.of("2001:0db8:0001:0002:ffff:ffff:ffff:ffff")).isEqualTo(key);
        assertThat(RequesterKey.of("2001:db8:1:3::1")).isNotEqualTo(key);
        assertThat(RequesterKey.of("fe80::1%en0")).isEqualTo("fe80:0:0:0::/64");
    }

    @Test
    void anIpv4MappedAddressIsItsIpv4Address() {
        assertThat(RequesterKey.of("::ffff:203.0.113.9")).isEqualTo("203.0.113.9");
    }

    /** Never resolved as a host name. */
    @Test
    void anythingElseSharesOneKey() {
        for (String odd : new String[]{null, "", "example.com", "not an address", "1:2", "abc"}) {
            assertThat(RequesterKey.of(odd)).as("%s", odd).isEqualTo("unknown");
        }
    }

    @Test
    void anIpv6AddressAlsoBelongsToASlashFortyEight() {
        assertThat(RequesterKey.site("2001:db8:1:2:aaaa::1")).isEqualTo("2001:db8:1::/48");
        assertThat(RequesterKey.site("2001:db8:1:ffff::1")).isEqualTo("2001:db8:1::/48");
        assertThat(RequesterKey.site("2001:db8:2:2::1")).isEqualTo("2001:db8:2::/48");
        for (String none : new String[]{"203.0.113.9", "::ffff:203.0.113.9", null, "example.com"}) {
            assertThat(RequesterKey.site(none)).as("%s", none).isNull();
        }
    }
}
