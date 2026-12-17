package nz.amldock.user.dto;

import nz.amldock.user.Role;

import java.time.Instant;

/**
 * A switched-off account already on the address being onboarded, as the creator may see it: enough
 * to say "is this the person coming back?" (V78). Role and branch are where they last were.
 */
public record EmailMatchDto(
        Long id,
        String publicId,
        String fullName,
        Role lastRole,
        Long lastBranchId,
        String lastBranchName,
        Instant deactivatedAt
) {}
