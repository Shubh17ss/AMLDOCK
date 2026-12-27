package nz.amldock.email;

import nz.amldock.user.Role;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Both onboarding emails say where the person was added: the branch, if the role has one, and the entity. */
class WelcomeEmailTest {

    private final WelcomeEmail email = new WelcomeEmail("https://app.amldock.nz/");

    @Test
    void aNewBranchUserIsToldTheirBranchAndEntity() {
        EmailMessage m = email.render("jane@firm.nz", "Jane", Role.AGENT, "Acme Realty", "Ponsonby");

        assertThat(m.htmlBody()).contains("created for you at <strong>Ponsonby</strong>,"
                + " <strong>Acme Realty</strong>, as <strong>Agent</strong>.");
        assertThat(m.textBody()).contains("created for you at Ponsonby, Acme Realty, as Agent.");
    }

    @Test
    void aNewFirmLevelUserIsToldTheEntityOnly() {
        EmailMessage m = email.render("jane@firm.nz", "Jane", Role.SENIOR_MANAGER, "Acme Realty", null);

        assertThat(m.htmlBody()).contains("created for you at <strong>Acme Realty</strong> as <strong>Senior Manager</strong>.");
        assertThat(m.textBody()).contains("created for you at Acme Realty as Senior Manager.");
    }

    @Test
    void aNewUserWithNoEntityIsToldTheRoleOnly() {
        EmailMessage m = email.render("root@amldock.nz", "Root", Role.ROOT, null, null);

        assertThat(m.htmlBody()).contains("created for you as <strong>Platform Administrator</strong>.").doesNotContain("null");
        assertThat(m.textBody()).contains("created for you as Platform Administrator.").doesNotContain("null");
    }

    @Test
    void anExistingUserAddedToABranchIsPointedAtThatBranch() {
        EmailMessage m = email.renderAddedToEntity("jane@firm.nz", "Jane", Role.AGENT, "Acme Realty", "Ponsonby");

        assertThat(m.subject()).isEqualTo("You've been added to Ponsonby, Acme Realty on AMLDOCK");
        assertThat(m.htmlBody())
                .contains("You've been added to a branch</h1>")
                .contains("added to <strong>Ponsonby</strong>, <strong>Acme Realty</strong>, as <strong>Agent</strong>.")
                .contains("choose Ponsonby from the branch picker")
                .doesNotContain("New reporting entity");
        assertThat(m.textBody())
                .contains("added to Ponsonby, Acme Realty, as Agent.")
                .contains("choose Ponsonby from the branch picker");
    }

    @Test
    void anExistingUserAddedToAWholeEntityIsPointedAtTheEntity() {
        EmailMessage m = email.renderAddedToEntity("jane@firm.nz", "Jane", Role.SENIOR_MANAGER, "Acme Realty", null);

        assertThat(m.subject()).isEqualTo("You've been added to Acme Realty on AMLDOCK");
        assertThat(m.htmlBody())
                .contains("New reporting entity</h1>")
                .contains("added to <strong>Acme Realty</strong> as <strong>Senior Manager</strong>.")
                .contains("choose Acme Realty from the reporting entity picker");
        assertThat(m.textBody()).contains("added to Acme Realty as Senior Manager.");
    }

    @Test
    void namesAreTextNeverMarkup() {
        for (EmailMessage m : new EmailMessage[] {
                email.render("jane@firm.nz", "Jane", Role.AGENT, "<i>Acme</i>", "<b>Ponsonby</b>"),
                email.renderAddedToEntity("jane@firm.nz", "Jane", Role.AGENT, "<i>Acme</i>", "<b>Ponsonby</b>")}) {
            assertThat(m.htmlBody()).contains("&lt;b&gt;Ponsonby&lt;/b&gt;").contains("&lt;i&gt;Acme&lt;/i&gt;")
                    .doesNotContain("<b>Ponsonby").doesNotContain("<i>Acme");
            assertThat(m.textBody()).contains("<b>Ponsonby</b>");
        }
    }
}
