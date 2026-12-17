package nz.amldock.user;

import java.security.SecureRandom;

/**
 * The User ID: 6 digits, the first never 0, unique per account and never reused. It is what tells
 * two accounts apart when they share an address (a leaver and their replacement; see
 * V78__user_public_id_and_email_reuse.sql). Shown and searched by; the numeric id stays the key.
 *
 * <p>900,000 values — a label, not a secret. The unique index on {@code app_user.public_id} has the
 * last word, and callers draw again on a clash.
 */
public final class UserPublicIds {

    public static final int LENGTH = 6;
    private static final SecureRandom RANDOM = new SecureRandom();

    private UserPublicIds() {}

    public static String newId() {
        return String.valueOf(100_000 + RANDOM.nextInt(900_000));
    }

    /** Whether a string could be a User ID at all — a cheap check before touching the database. */
    public static boolean isWellFormed(String s) {
        if (s == null || s.length() != LENGTH || s.charAt(0) == '0') return false;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        }
        return true;
    }
}
