package nz.amldock.common.ratelimit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

/**
 * How many paid calls one person may cause in a day (audit findings 65 and 69). It bounds what a
 * stolen session can add to the AWS and OpenSanctions bills, and how much of the queues every
 * firm shares it can fill.
 *
 * <p>Follows the account across all its firms and branches. The day is New Zealand's, so it turns
 * over while nobody is working.
 */
@Component
public class BilledUsageLimit {

    private static final Logger log = LoggerFactory.getLogger(BilledUsageLimit.class);
    private static final ZoneId ZONE = ZoneId.of("Pacific/Auckland");

    private final JdbcTemplate jdbc;
    private final Map<BilledCall, Integer> perDay;
    private final Clock clock;

    // The env variables are read directly too: application.yml is local to each machine, and a
    // copy without the entries must still honour them.
    @Autowired
    public BilledUsageLimit(JdbcTemplate jdbc,
                            @Value("${amldock.ocr.scans-per-day:${OCR_SCANS_PER_DAY:200}}") int scans,
                            @Value("${amldock.pep.checks-per-day:${PEP_CHECKS_PER_DAY:200}}") int checks,
                            @Value("${amldock.pep.lookups-per-day:${PEP_LOOKUPS_PER_DAY:200}}") int lookups,
                            @Value("${amldock.eiv.links-per-day:${EIV_LINKS_PER_DAY:50}}") int eivLinks) {
        this(jdbc, scans, checks, lookups, eivLinks, Clock.systemUTC());
    }

    BilledUsageLimit(JdbcTemplate jdbc, int scans, int checks, int lookups, int eivLinks, Clock clock) {
        this.jdbc = jdbc;
        this.perDay = Map.of(BilledCall.ID_SCAN, scans, BilledCall.PEP_CHECK, checks,
                BilledCall.PEP_LOOKUP, lookups, BilledCall.EIV_LINK, eivLinks);
        this.clock = clock;
    }

    public int perDay(BilledCall call) {
        return perDay.get(call);
    }

    /**
     * Takes one from the person's allowance for today, or returns false when none is left.
     *
     * <p>Joins the caller's transaction, so a save that fails takes nothing. One statement adds and
     * checks, and holds the row until that transaction ends, so parallel requests cannot all pass.
     */
    @Transactional
    public boolean tryUse(Long userId, BilledCall call) {
        int max = perDay(call);
        boolean allowed = max > 0 && jdbc.update("""
                INSERT INTO billed_usage (app_user_id, kind, usage_day, used) VALUES (?, ?, ?, 1)
                ON CONFLICT (app_user_id, kind, usage_day)
                DO UPDATE SET used = billed_usage.used + 1 WHERE billed_usage.used < ?
                """, userId, call.name(), Date.valueOf(LocalDate.ofInstant(clock.instant(), ZONE)), max) == 1;
        if (!allowed) log.warn("User {} has used all {} {} calls for today", userId, max, call);
        return allowed;
    }
}
