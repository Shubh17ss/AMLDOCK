package nz.amldock.email;

import nz.amldock.user.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Renders the onboarding email a new user receives after they are created. Accounts are
 * passwordless — the user signs in with their email and a one-time code (OTP), so the email
 * just points them to the sign-in page rather than carrying a temporary password.
 *
 * <p>Both emails here say where the person was added: the branch, for a role that sits in one, and
 * the reporting entity. Either name may be null, and is then left out.
 */
@Component
public class WelcomeEmail {

    private static final String SUBJECT = "Welcome to AMLDOCK — your account is ready";

    private final String appBaseUrl;

    public WelcomeEmail(@Value("${APP_BASE_URL:http://localhost:5173}") String appBaseUrl) {
        // Strip trailing slash so we can append paths cleanly.
        this.appBaseUrl = appBaseUrl.endsWith("/")
                ? appBaseUrl.substring(0, appBaseUrl.length() - 1)
                : appBaseUrl;
    }

    public EmailMessage render(String recipientEmail, String fullName, Role role,
                               String entityName, String branchName) {
        String loginUrl = appBaseUrl + "/login";
        String roleLabel = prettyRole(role);
        String place = place(entityName, branchName);
        String at = place == null ? "" : " at " + place + (branchName == null ? "" : ",");

        String text = """
                Hi %s,

                An AMLDOCK account has been created for you%s as %s.

                Sign in at: %s
                Email:      %s

                Your account is passwordless — enter your email at sign-in and we'll send you a
                one-time code to complete login.

                If you weren't expecting this email, please contact your administrator.

                — AMLDOCK
                """.formatted(fullName, at, roleLabel, loginUrl, recipientEmail);

        String body = EmailLayout.paragraph("Hi " + escape(fullName) + ",")
                + EmailLayout.paragraph("An AMLDOCK account has been created for you"
                        + (place == null ? "" : " at " + strongPlace(entityName, branchName)) + " as <strong>"
                        + escape(roleLabel) + "</strong>.")
                + EmailLayout.paragraph("Sign in with <strong>" + escape(recipientEmail) + "</strong>.")
                + EmailLayout.paragraph("Your account is passwordless: enter your email at sign-in and we'll"
                        + " send you a one-time code to complete login.")
                + EmailLayout.button(loginUrl, "Sign in")
                + EmailLayout.finePrint("If you weren't expecting this email, contact your administrator.");
        String html = EmailLayout.page("Welcome to AMLDOCK", body);

        return EmailMessage.of(recipientEmail, SUBJECT, html, text);
    }

    /**
     * For an existing account given another place: a branch, in an entity they may already belong to,
     * or a whole reporting entity. No new account, nothing to set up: it says where they now also
     * belong and how to get there — the picker in the sidebar, once signed in.
     */
    public EmailMessage renderAddedToEntity(String recipientEmail, String fullName, Role role,
                                            String entityName, String branchName) {
        String loginUrl = appBaseUrl + "/login";
        String roleLabel = prettyRole(role);
        boolean toBranch = branchName != null;
        String entity = entityName == null && !toBranch ? "a new reporting entity" : entityName;
        String place = place(entity, branchName);
        String choose = toBranch ? branchName : entity;
        String picker = toBranch ? "branch picker" : "reporting entity picker";
        String subject = "You've been added to " + place + " on AMLDOCK";

        String text = """
                Hi %s,

                Your AMLDOCK account has been added to %s%s as %s.

                Sign in as usual at %s with %s, then choose %s from the %s
                in the sidebar.

                If you weren't expecting this email, please contact your administrator.

                — AMLDOCK
                """.formatted(fullName, place, toBranch ? "," : "", roleLabel, loginUrl, recipientEmail, choose, picker);

        String body = EmailLayout.paragraph("Hi " + escape(fullName) + ",")
                + EmailLayout.paragraph("Your AMLDOCK account has been added to " + strongPlace(entity, branchName)
                        + " as <strong>" + escape(roleLabel) + "</strong>.")
                + EmailLayout.paragraph("Sign in as usual with <strong>" + escape(recipientEmail)
                        + "</strong>, then choose " + escape(choose) + " from the " + picker + " in the sidebar.")
                + EmailLayout.button(loginUrl, "Sign in")
                + EmailLayout.finePrint("If you weren't expecting this email, contact your administrator.");
        String html = EmailLayout.page(toBranch ? "You've been added to a branch" : "New reporting entity", body);

        return EmailMessage.of(recipientEmail, subject, html, text);
    }

    /** {@code Ponsonby, Acme Realty}; whichever is known, or null when neither is. */
    private static String place(String entityName, String branchName) {
        if (branchName == null) return entityName;
        return entityName == null ? branchName : branchName + ", " + entityName;
    }

    /** {@link #place} in bold for the HTML, with the comma that closes it after a branch. */
    private static String strongPlace(String entityName, String branchName) {
        if (branchName == null) return "<strong>" + escape(entityName) + "</strong>";
        return "<strong>" + escape(branchName) + "</strong>,"
                + (entityName == null ? "" : " <strong>" + escape(entityName) + "</strong>,");
    }

    static String prettyRole(Role role) {
        return switch (role) {
            case ROOT -> "Platform Administrator";
            case AML_COMPLIANCE_OFFICER -> "AML Compliance Officer";
            case AML_SUPPORT_OFFICER -> "AML Support Officer";
            case SENIOR_MANAGER -> "Senior Manager";
            case SALES_MANAGER -> "Sales Manager";
            case AGENT -> "Agent";
            case AGENT_PA -> "Agent PA";
            case ADMIN -> "Branch Admin";
            case AUDIT -> "Auditor";
            case FINANCE -> "Finance";
        };
    }

    private static String escape(String s) {
        return EmailLayout.escape(s);
    }
}
