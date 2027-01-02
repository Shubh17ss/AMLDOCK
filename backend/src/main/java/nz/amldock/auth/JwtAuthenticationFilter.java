package nz.amldock.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import nz.amldock.user.Role;
import nz.amldock.user.TokenState;
import nz.amldock.user.UserPrincipal;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Optional;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String ACCESS_COOKIE = "amldock_access";

    private final JwtService jwt;
    private final TokenStateCache tokenStates;

    public JwtAuthenticationFilter(JwtService jwt, TokenStateCache tokenStates) {
        this.jwt = jwt;
        this.tokenStates = tokenStates;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = resolveToken(request);
        if (token != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            try {
                Claims claims = jwt.parse(token);
                Long userId = Long.parseLong(claims.getSubject());
                String email = claims.get("email", String.class);
                String roleName = claims.get("role", String.class);
                Number firmIdNum = claims.get("firmId", Number.class);
                Long firmId = firmIdNum == null ? null : firmIdNum.longValue();
                Number branchIdNum = claims.get("branchId", Number.class);
                Long branchId = branchIdNum == null ? null : branchIdNum.longValue();
                Role role = Role.valueOf(roleName);
                // Tokens minted before the claim existed carry none; they match version 0 until
                // they expire. Any change to the user since issue has moved past 0.
                Number tvNum = claims.get(JwtService.TOKEN_VERSION_CLAIM, Number.class);
                int tokenVersion = tvNum == null ? 0 : tvNum.intValue();

                // A token from before this claim existed is refused, as for the seat below: letting it
                // through would let it re-issue a session with no known start.
                Number signedIn = claims.get(JwtService.SIGNED_IN_CLAIM, Number.class);

                // The claims are trusted as signed, except for whether they still hold: a user
                // deactivated, deleted, re-scoped or re-roled since issue is refused here (F6).
                // An empty context means 401; the client's refresh then fails too, because the
                // same change revoked the refresh tokens.
                Optional<TokenState> current = tokenStates.get(userId);
                if (signedIn != null && holds(current, tokenVersion) && seatHolds(claims, role)) {
                    UserPrincipal principal =
                            new UserPrincipal(userId, email, null, role, firmId, branchId, true,
                                    Instant.ofEpochSecond(signedIn.longValue()));
                    UsernamePasswordAuthenticationToken auth =
                            new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
                    auth.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(auth);
                }
            } catch (JwtException | IllegalArgumentException ignored) {
                // invalid token — leave context empty, will be 401'd later if endpoint requires auth
            }
        }
        chain.doFilter(request, response);
    }

    /**
     * Whether the seat the session is in still stands (audit finding 18). Kept apart from the
     * account's own version so that one entity changing its seat ends the sessions in that seat and
     * no others. ROOT has no seat. A token from before the claim existed is refused, and the
     * client's refresh, which is still good, brings one that has it.
     */
    private boolean seatHolds(Claims claims, Role role) {
        if (role.seesAllFirms()) return true;
        Number seatId = claims.get(JwtService.SEAT_CLAIM, Number.class);
        Number seatVersion = claims.get(JwtService.SEAT_VERSION_CLAIM, Number.class);
        return seatId != null && seatVersion != null
                && holds(tokenStates.getSeat(seatId.longValue()), seatVersion.intValue());
    }

    private static boolean holds(Optional<TokenState> current, int version) {
        return current.isPresent() && current.get().active() && current.get().tokenVersion() == version;
    }

    private String resolveToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7);
        }
        if (request.getCookies() != null) {
            for (Cookie c : request.getCookies()) {
                if (ACCESS_COOKIE.equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }
}
