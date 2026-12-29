package nz.amldock.announcement;

import nz.amldock.announcement.dto.AnnouncementDto;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** /api/announcements: ROOT sends and manages; everyone reads and dismisses their banners. */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class AnnouncementControllerWebTest {

    private static final String BASE = "/api/announcements";
    private static final String BODY = "{\"title\":\"Maintenance\",\"message\":\"Down Saturday 9pm\"}";

    @Autowired MockMvc mvc;
    @MockitoBean AnnouncementService announcements;

    private static RequestPostProcessor as(Role role) {
        var p = new UserPrincipal(7L, "u@test.invalid", null, role,
                role == Role.ROOT ? null : 1L, role.requiresBranch() ? 10L : null, true);
        return authentication(new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    @Test
    void rootSendsListsCountsAndEnds() throws Exception {
        when(announcements.create(any(), any(), any())).thenReturn(new AnnouncementDto(1L, "t", "m", "r",
                Instant.now(), null, null, "LIVE", 3, 0, 3, 0));
        mvc.perform(post(BASE).with(as(Role.ROOT)).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated());
        mvc.perform(get(BASE).with(as(Role.ROOT))).andExpect(status().isOk());
        mvc.perform(get(BASE + "/audience-count").with(as(Role.ROOT))).andExpect(status().isOk());
        mvc.perform(post(BASE + "/1/end-banner").with(as(Role.ROOT))).andExpect(status().isNoContent());
    }

    @Test
    void nobodyElseMaySendOrManage() throws Exception {
        for (Role r : new Role[]{Role.AML_COMPLIANCE_OFFICER, Role.SENIOR_MANAGER, Role.AGENT}) {
            mvc.perform(post(BASE).with(as(r)).contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isForbidden());
            mvc.perform(get(BASE).with(as(r))).andExpect(status().isForbidden());
            mvc.perform(get(BASE + "/audience-count").with(as(r))).andExpect(status().isForbidden());
            mvc.perform(post(BASE + "/1/end-banner").with(as(r))).andExpect(status().isForbidden());
        }
        verify(announcements, never()).create(any(), any(), any());
    }

    @Test
    void anyoneReadsAndDismissesTheirBanners_AnAuditorToo() throws Exception {
        when(announcements.active()).thenReturn(List.of());
        for (Role r : new Role[]{Role.AGENT, Role.AUDIT, Role.ROOT}) {
            mvc.perform(get(BASE + "/active").with(as(r))).andExpect(status().isOk());
            // servletPath set because the read-only filter matches on it (see PlatformIssueControllerWebTest).
            mvc.perform(post(BASE + "/1/dismiss").servletPath(BASE + "/1/dismiss").with(as(r)))
                    .andExpect(status().isNoContent());
        }
    }

    @Test
    void anAuditorStillCannotSend() throws Exception {
        mvc.perform(post(BASE).servletPath(BASE).with(as(Role.AUDIT))
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
    }

    @Test
    void aBlankTitleIs400() throws Exception {
        mvc.perform(post(BASE).with(as(Role.ROOT)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\" \",\"message\":\"x\"}"))
                .andExpect(status().isBadRequest());
    }
}
