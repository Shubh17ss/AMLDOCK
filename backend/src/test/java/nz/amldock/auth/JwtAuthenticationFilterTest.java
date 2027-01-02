package nz.amldock.auth;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import nz.amldock.user.Role;
import nz.amldock.user.TokenState;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * F6: an access token holds only while the user it names is still active and still at the token
 * version it was issued with. A change to the user ends it at once, not at expiry.
 */
@ExtendWith(MockitoExtension.class)
class JwtAuthenticationFilterTest {

    static final String SECRET = "test-only-secret-test-only-secret-0123456789";

    static final Long SEAT = 55L;
    static final Instant SIGNED_IN = Instant.ofEpochSecond(1_800_000_000L);

    @Mock TokenStateCache tokenStates;

    final JwtService jwt = new JwtService(SECRET, 15);
    JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthenticationFilter(jwt, tokenStates);
        seatIs(new TokenState(0, true));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    /** Runs the filter with the token as a bearer header; returns who the request ran as, if anyone. */
    private Authentication run(String token) throws Exception {
        var req = new MockHttpServletRequest("GET", "/api/deals");
        req.addHeader("Authorization", "Bearer " + token);
        Authentication[] seen = new Authentication[1];
        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest r, jakarta.servlet.ServletResponse s) {
                seen[0] = SecurityContextHolder.getContext().getAuthentication();
            }
        });
        return seen[0];
    }

    private String tokenAtVersion(int tv) {
        return tokenInSeat(tv, 0);
    }

    private String tokenInSeat(int tv, int seatVersion) {
        return jwt.generateAccessToken(7L, "a@firm.nz", Role.AGENT, 1L, 10L, tv, SEAT, seatVersion,
                SIGNED_IN, jwt.accessTtl());
    }

    private void seatIs(TokenState state) {
        org.mockito.Mockito.lenient().when(tokenStates.getSeat(SEAT)).thenReturn(Optional.ofNullable(state));
    }

    @Test
    void aCurrentTokenAuthenticates() throws Exception {
        when(tokenStates.get(7L)).thenReturn(Optional.of(new TokenState(2, true)));

        Authentication auth = run(tokenAtVersion(2));

        assertThat(auth).isNotNull();
        assertThat(((UserPrincipal) auth.getPrincipal()).role()).isEqualTo(Role.AGENT);
        assertThat(((UserPrincipal) auth.getPrincipal()).signedInAt()).isEqualTo(SIGNED_IN);
    }

    @Test
    void aTokenFromBeforeAChangeIsRefused() throws Exception {
        when(tokenStates.get(7L)).thenReturn(Optional.of(new TokenState(3, true)));

        assertThat(run(tokenAtVersion(2))).isNull();
    }

    @Test
    void aDeactivatedUserIsRefused() throws Exception {
        when(tokenStates.get(7L)).thenReturn(Optional.of(new TokenState(2, false)));

        assertThat(run(tokenAtVersion(2))).isNull();
    }

    @Test
    void aDeletedUserIsRefused() throws Exception {
        when(tokenStates.get(7L)).thenReturn(Optional.empty());

        assertThat(run(tokenAtVersion(0))).isNull();
    }

    /* ---------- the seat (audit finding 18) ---------- */

    @Test
    void aTokenHoldsOnlyWhileItsSeatDoes() throws Exception {
        when(tokenStates.get(7L)).thenReturn(Optional.of(new TokenState(2, true)));

        seatIs(new TokenState(4, true));
        assertThat(run(tokenInSeat(2, 4))).isNotNull();
        SecurityContextHolder.clearContext();

        assertThat(run(tokenInSeat(2, 3))).as("from before the seat changed").isNull();
        seatIs(new TokenState(4, false));
        assertThat(run(tokenInSeat(2, 4))).as("seat switched off").isNull();
        seatIs(null);
        assertThat(run(tokenInSeat(2, 4))).as("seat removed").isNull();
    }

    /** The shape of a token minted before the deploy. The client refreshes, and carries on. */
    @Test
    void aTokenThatNamesNoSeatIsRefused() throws Exception {
        when(tokenStates.get(7L)).thenReturn(Optional.of(new TokenState(0, true)));

        assertThat(run(jwt.generateAccessToken(7L, "a@firm.nz", Role.AGENT, 1L, 10L, 0, null, 0,
                SIGNED_IN, jwt.accessTtl()))).isNull();
    }

    @Test
    void rootHasNoSeatAndNeedsNone() throws Exception {
        when(tokenStates.get(7L)).thenReturn(Optional.of(new TokenState(2, true)));

        assertThat(run(jwt.generateAccessToken(7L, "root@amldock.com", Role.ROOT, null, null, 2, null, 0,
                SIGNED_IN, jwt.accessTtl())))
                .isNotNull();
    }

    /** Also the shape of a token from before a deploy: good in every way but the missing sign-in time. */
    @Test
    void aTokenThatDoesNotSayWhenItsSessionBeganIsRefused() throws Exception {
        when(tokenStates.get(7L)).thenReturn(Optional.of(new TokenState(2, true)));
        String token = Jwts.builder()
                .subject("7")
                .claim("role", "AGENT")
                .claim(JwtService.TOKEN_VERSION_CLAIM, 2)
                .claim(JwtService.SEAT_CLAIM, SEAT)
                .claim(JwtService.SEAT_VERSION_CLAIM, 0)
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();

        assertThat(run(token)).isNull();
    }
}
