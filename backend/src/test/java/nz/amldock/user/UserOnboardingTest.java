package nz.amldock.user;

import nz.amldock.audit.AuditService;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import nz.amldock.email.WelcomeEmail;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The ids a user was added under reach their email as names. */
@ExtendWith(MockitoExtension.class)
class UserOnboardingTest {

    @Mock EmailService email;
    @Mock AuditService audit;
    @Mock RealEstateFirmRepository firms;
    @Mock FirmBranchRepository branches;

    UserOnboarding onboarding;
    final User jane = new User();

    @BeforeEach
    void setUp() {
        onboarding = new UserOnboarding(email, new WelcomeEmail("https://app.test"), audit, firms, branches);
        jane.setEmail("jane@firm.nz");
        jane.setFullName("Jane");
        jane.setRole(Role.AGENT);
        RealEstateFirm firm = new RealEstateFirm();
        firm.setName("Acme Realty");
        FirmBranch branch = new FirmBranch();
        branch.setName("Ponsonby");
        lenient().when(firms.findById(1L)).thenReturn(Optional.of(firm));
        lenient().when(branches.findById(10L)).thenReturn(Optional.of(branch));
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));
    }

    @Test
    void bothEmailsNameTheBranchAndEntity() {
        onboarding.sendWelcome(jane, 1L, 10L);
        assertThat(sent().textBody()).contains("at Ponsonby, Acme Realty, as Agent.");

        org.mockito.Mockito.clearInvocations(email);
        onboarding.sendAddedToEntity(jane, 1L, 10L, Role.AGENT);
        assertThat(sent().subject()).isEqualTo("You've been added to Ponsonby, Acme Realty on AMLDOCK");
    }

    @Test
    void aBranchThatCannotBeFoundIsLeftOut() {
        when(branches.findById(99L)).thenReturn(Optional.empty());
        onboarding.sendWelcome(jane, 1L, 99L);
        assertThat(sent().textBody()).contains("at Acme Realty as Agent.").doesNotContain("null");
    }

    private EmailMessage sent() {
        ArgumentCaptor<EmailMessage> message = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email).send(message.capture());
        return message.getValue();
    }
}
