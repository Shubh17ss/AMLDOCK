package nz.amldock.auth;

import nz.amldock.user.FirmMembershipRepository;
import nz.amldock.user.TokenState;
import nz.amldock.user.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * The current {@link TokenState} of each user, and of each seat, for
 * {@link JwtAuthenticationFilter} to check every access token against (security scan F6, audit
 * finding 18).
 *
 * <p>Cached for a few seconds, because Postgres is the platform's bottleneck (see perf/reports)
 * and a lookup per request would add up at load. Two primary-key reads per active user per TTL
 * are negligible. The instance that changes a user evicts at once; other instances catch up within
 * the TTL, instead of the access token's fifteen minutes.
 */
@Component
public class TokenStateCache {

    /** Marks "no such row" in the maps, so a stale token for a deleted one doesn't hit the DB each time. */
    private static final TokenState MISSING = new TokenState(Integer.MIN_VALUE, false);

    private record Entry(TokenState state, long loadedAt) {}

    private final UserRepository users;
    private final FirmMembershipRepository seats;
    private final long ttlMillis;
    private final LongSupplier clock;
    private final ConcurrentHashMap<Long, Entry> userStates = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Entry> seatStates = new ConcurrentHashMap<>();

    @Autowired // two constructors: tell Spring which one is for it (the other is for tests)
    public TokenStateCache(UserRepository users, FirmMembershipRepository seats,
                           @Value("${TOKEN_STATE_TTL_SECONDS:30}") long ttlSeconds) {
        this(users, seats, Duration.ofSeconds(ttlSeconds), System::currentTimeMillis);
    }

    TokenStateCache(UserRepository users, FirmMembershipRepository seats, Duration ttl, LongSupplier clock) {
        this.users = users;
        this.seats = seats;
        this.ttlMillis = ttl.toMillis();
        this.clock = clock;
    }

    /** The user's state, or empty if the user no longer exists. */
    public Optional<TokenState> get(Long userId) {
        return get(userStates, userId, users::findTokenState);
    }

    /** The seat's state, or empty if it no longer exists. */
    public Optional<TokenState> getSeat(Long membershipId) {
        return get(seatStates, membershipId, seats::findTokenState);
    }

    private Optional<TokenState> get(ConcurrentHashMap<Long, Entry> entries, Long id,
                                     Function<Long, Optional<TokenState>> load) {
        long now = clock.getAsLong();
        Entry e = entries.get(id);
        if (e == null || now - e.loadedAt() >= ttlMillis) {
            e = new Entry(load.apply(id).orElse(MISSING), now);
            entries.put(id, e);
        }
        return e.state() == MISSING ? Optional.empty() : Optional.of(e.state());
    }

    /**
     * Forget a user once the current transaction commits, so the next request reads the new
     * version. Evicting before the commit would let a concurrent request re-cache the old row.
     */
    public void evictAfterCommit(Long userId) {
        evictAfterCommit(userStates, userId);
    }

    /** As {@link #evictAfterCommit(Long)}, for one seat. */
    public void evictSeatAfterCommit(Long membershipId) {
        evictAfterCommit(seatStates, membershipId);
    }

    private static void evictAfterCommit(ConcurrentHashMap<Long, Entry> entries, Long id) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    entries.remove(id);
                }
            });
        } else {
            entries.remove(id);
        }
    }
}
