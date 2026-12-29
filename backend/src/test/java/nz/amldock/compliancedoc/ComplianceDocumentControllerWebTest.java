package nz.amldock.compliancedoc;

import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A register's activity trail is raw audit rows, with IP addresses and ROOT staff's emails, so it
 * is ROOT's alone, like /api/audit. The register itself stays open to compliance and the auditor.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ComplianceDocumentControllerWebTest {

    private static final String BASE = "/api/compliance-documents";

    @Autowired MockMvc mvc;
    @MockitoBean ComplianceDocumentService documents;

    private static RequestPostProcessor as(Role role) {
        var p = new UserPrincipal(7L, "u@test.invalid", null, role,
                role == Role.ROOT ? null : 1L, role.requiresBranch() ? 10L : null, true);
        return authentication(new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = "ROOT", mode = EnumSource.Mode.EXCLUDE)
    void theActivityTrailIsRefusedToEveryoneButRoot(Role role) throws Exception {
        mvc.perform(get(BASE + "/activity").param("category", "RISK_ASSESSMENT").with(as(role)))
                .andExpect(status().isForbidden());
        verify(documents, never()).activity(any(), any(), any());
    }

    @Test
    void rootReadsTheActivityTrail() throws Exception {
        mvc.perform(get(BASE + "/activity").param("category", "RISK_ASSESSMENT").with(as(Role.ROOT)))
                .andExpect(status().isOk());
        verify(documents).activity(ComplianceDocCategory.RISK_ASSESSMENT, null, null);
    }

    @ParameterizedTest
    @EnumSource(value = Role.class,
            names = {"ROOT", "AML_COMPLIANCE_OFFICER", "AML_SUPPORT_OFFICER", "SENIOR_MANAGER", "AUDIT"})
    void theRegisterItselfStaysOpen(Role role) throws Exception {
        mvc.perform(get(BASE).param("category", "RISK_ASSESSMENT").with(as(role))).andExpect(status().isOk());
    }
}
