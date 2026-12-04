package nz.amldock.user.dto;

import java.util.List;

/**
 * Bulk user import payload, from the Excel upload in the add-user dialog.
 *
 * <p>The firm context comes from the screen the importer is on: ROOT supplies
 * {@code realEstateFirmId}; for every other role it is ignored and forced to the importer's own firm.
 *
 * <p>{@code firmBranchId} is the one branch every branch-bound row (sales manager, branch admin,
 * agent, agent PA, auditor, finance) joins. Firm-wide rows (compliance and support officers, senior
 * managers) ignore it. A sales manager's rows always go to their own branch, whatever is sent.
 *
 * <p>Each row's {@code role} is a raw string so the service can normalise it and report friendly,
 * row-level errors.
 */
public record BulkCreateUsersRequest(
        Long realEstateFirmId,
        Long firmBranchId,
        List<Row> rows
) {
    public record Row(String fullName, String email, String role) {}
}
