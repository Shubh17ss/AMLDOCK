package nz.amldock.email;

import nz.amldock.issue.PlatformIssue;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The two emails a reported issue sends: the details to each platform administrator (ROOT), with
 * Reply-To set to the reporter, and an acknowledgement to the reporter.
 */
@Component
public class PlatformIssueEmail {

    private final String appBaseUrl;

    public PlatformIssueEmail(@Value("${APP_BASE_URL:http://localhost:5173}") String appBaseUrl) {
        this.appBaseUrl = appBaseUrl.endsWith("/")
                ? appBaseUrl.substring(0, appBaseUrl.length() - 1)
                : appBaseUrl;
    }

    public EmailMessage renderForAdmin(String recipientEmail, PlatformIssue issue,
                                       String firmName, String branchName) {
        String issuesUrl = appBaseUrl + "/platform-console/issues";
        String reporter = reporter(issue);
        String role = WelcomeEmail.prettyRole(issue.getRaisedByRole());
        String where = firmName == null ? "No reporting entity"
                : branchName == null ? firmName : firmName + ", " + branchName;
        String page = issue.getPagePath() == null ? "Not recorded" : issue.getPagePath();
        String subject = oneLine("Issue #" + issue.getId() + " reported by " + reporter
                + (firmName == null ? "" : " (" + firmName + ")"));

        String text = """
                An issue has been reported on AMLDOCK.

                Issue:     #%d
                Reported:  %s (%s), %s
                Entity:    %s
                Page:      %s

                %s

                Review it at: %s
                Reply to this email to answer the reporter directly.

                — AMLDOCK
                """.formatted(issue.getId(), reporter, issue.getRaisedByEmail(), role, where, page,
                issue.getDescription(), issuesUrl);

        String body = EmailLayout.paragraph("An issue has been reported on AMLDOCK.")
                + EmailLayout.paragraph("<strong>Issue:</strong> #" + issue.getId()
                        + "<br><strong>Reported by:</strong> " + EmailLayout.escape(reporter)
                        + " (" + EmailLayout.escape(issue.getRaisedByEmail()) + "), " + EmailLayout.escape(role)
                        + "<br><strong>Entity:</strong> " + EmailLayout.escape(where)
                        + "<br><strong>Page:</strong> " + EmailLayout.escape(page))
                + EmailLayout.paragraph(EmailLayout.escape(issue.getDescription()).replace("\n", "<br>"))
                + EmailLayout.button(issuesUrl, "Open Issues")
                + EmailLayout.finePrint("Reply to this email to answer the reporter directly.");
        String html = EmailLayout.page(EmailLayout.logoUrl(appBaseUrl), "Issue reported", body);

        return EmailMessage.of(recipientEmail, subject, html, text)
                .withSender(null, issue.getRaisedByEmail());
    }

    public EmailMessage renderAcknowledgement(PlatformIssue issue) {
        String name = issue.getRaisedByName() == null || issue.getRaisedByName().isBlank()
                ? "there" : issue.getRaisedByName().trim().split("\\s+")[0];
        String subject = "We've received your issue report (#" + issue.getId() + ")";

        String text = """
                Hi %s,

                Thanks for letting us know. We've received your issue report (#%d) and the AMLDOCK
                team will look into it and follow up with you.

                What you reported:

                %s

                — AMLDOCK
                """.formatted(name, issue.getId(), issue.getDescription());

        String body = EmailLayout.paragraph("Hi " + EmailLayout.escape(name) + ",")
                + EmailLayout.paragraph("Thanks for letting us know. We've received your issue report (#"
                        + issue.getId() + ") and the AMLDOCK team will look into it and follow up with you.")
                + EmailLayout.paragraph("<strong>What you reported:</strong><br>"
                        + EmailLayout.escape(issue.getDescription()).replace("\n", "<br>"));
        String html = EmailLayout.page(EmailLayout.logoUrl(appBaseUrl), "Issue received", body);

        return EmailMessage.of(issue.getRaisedByEmail(), subject, html, text);
    }

    private static String reporter(PlatformIssue issue) {
        String n = issue.getRaisedByName();
        return n == null || n.isBlank() ? issue.getRaisedByEmail() : n.trim();
    }

    private static String oneLine(String s) {
        return s.replaceAll("[\\r\\n]+", " ").trim();
    }
}
