package nz.amldock.user.vetting;

import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Vetting is for whoever manages users, on every route. */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class UserVettingControllerWebTest {

    private static final String BASE = "/api/users/5/vetting";

    @Autowired MockMvc mvc;
    @MockitoBean UserVettingService vetting;

    private static RequestPostProcessor as(Role role) {
        var p = new UserPrincipal(7L, "u@test.invalid", null, role,
                role == Role.ROOT ? null : 1L, role.requiresBranch() ? 10L : null, true);
        return authentication(new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, mode = EnumSource.Mode.EXCLUDE,
            names = {"ROOT", "AML_COMPLIANCE_OFFICER", "AML_SUPPORT_OFFICER", "SENIOR_MANAGER"})
    void everyoneElseIsRefused(Role role) throws Exception {
        List<MockHttpServletRequestBuilder> routes = List.of(
                get(BASE),
                put(BASE).contentType(MediaType.APPLICATION_JSON).content("{}"),
                post(BASE + "/documents/upload-url").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":1}"),
                post(BASE + "/documents/1/confirm"),
                get(BASE + "/documents/1/download-url"),
                delete(BASE + "/documents/1"));
        for (MockHttpServletRequestBuilder route : routes) {
            mvc.perform(route.with(as(role))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(vetting);
    }

    @ParameterizedTest
    @EnumSource(value = Role.class,
            names = {"ROOT", "AML_COMPLIANCE_OFFICER", "AML_SUPPORT_OFFICER", "SENIOR_MANAGER"})
    void userManagersAreLetIn(Role role) throws Exception {
        mvc.perform(get(BASE).param("firmId", "1").param("membershipId", "9").with(as(role)))
                .andExpect(status().isOk());
        verify(vetting).get(any(), eq(5L), eq(1L), eq(9L));
    }
}
