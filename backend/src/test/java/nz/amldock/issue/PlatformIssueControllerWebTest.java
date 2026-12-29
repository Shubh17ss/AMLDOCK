package nz.amldock.issue;

import nz.amldock.issue.dto.PlatformIssueDto;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * /api/platform-issues: anyone signed in reports — an auditor included, past the read-only filter;
 * only ROOT lists and resolves.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PlatformIssueControllerWebTest {

    private static final String BASE = "/api/platform-issues";
    private static final String BODY = "{\"description\":\"Export hangs\",\"pagePath\":\"/dashboard\"}";

    @Autowired MockMvc mvc;
    @MockitoBean PlatformIssueService issues;

    /** A real UserPrincipal, so AuditReadOnlyFilter sees the role as it does in production. */
    private static RequestPostProcessor as(Role role) {
        var p = new UserPrincipal(7L, "u@test.invalid", null, role,
                role == Role.ROOT ? null : 1L, role.requiresBranch() ? 10L : null, true);
        return authentication(new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    private static PlatformIssueDto dto() {
        return new PlatformIssueDto(900L, "Aaron", "a@test.invalid", Role.AGENT, 1L, "Harbour", 10L,
                "Ponsonby", "/dashboard", "Export hangs", PlatformIssueStatus.OPEN, Instant.now(), null);
    }

    @Test
    void anAgentMayReportAnIssue() throws Exception {
        when(issues.raise(anyString(), anyString())).thenReturn(dto());
        mvc.perform(post(BASE).with(as(Role.AGENT)).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(900));
    }

    @Test
    void anAuditorMayReportAnIssueDespiteReadOnly() throws Exception {
        when(issues.raise(anyString(), anyString())).thenReturn(dto());
        // The read-only filter matches the servlet path, which MockMvc leaves empty unless told;
        // the DispatcherServlet is mapped at "/", so in the app it is the whole path.
        mvc.perform(post(BASE).servletPath(BASE).with(as(Role.AUDIT))
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated());
    }

    @Test
    void anAuditorStillMayNotResolve() throws Exception {
        mvc.perform(post(BASE + "/900/resolve").servletPath(BASE + "/900/resolve").with(as(Role.AUDIT)))
                .andExpect(status().isForbidden());
        verify(issues, never()).resolve(any());
    }

    @Test
    void aBlankDescriptionIs400() throws Exception {
        mvc.perform(post(BASE).with(as(Role.AGENT)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"  \"}"))
                .andExpect(status().isBadRequest());
        verify(issues, never()).raise(any(), any());
    }

    @Test
    void signedOutIs401() throws Exception {
        mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void onlyRootListsAndResolves() throws Exception {
        when(issues.list()).thenReturn(List.of(dto()));
        mvc.perform(get(BASE).with(as(Role.ROOT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].firmBranchName").value("Ponsonby"))
                .andExpect(jsonPath("$[0].raisedByRole").value("AGENT"));
        mvc.perform(post(BASE + "/900/resolve").with(as(Role.ROOT))).andExpect(status().isNoContent());

        for (Role r : new Role[]{Role.AGENT, Role.AML_COMPLIANCE_OFFICER, Role.SENIOR_MANAGER}) {
            mvc.perform(get(BASE).with(as(r))).andExpect(status().isForbidden());
            mvc.perform(post(BASE + "/1/resolve").with(as(r))).andExpect(status().isForbidden());
        }
    }
}
