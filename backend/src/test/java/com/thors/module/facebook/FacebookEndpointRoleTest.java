package com.thors.module.facebook;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Màn hình Social POS (/api/facebook/webhook/**) chỉ cho OWNER / FAMILY_MEMBER; khách hàng bị chặn 403.
 * Page token để trống để test không gọi ra Facebook Graph API thật.
 */
@SpringBootTest(properties = "thors.facebook.page-token=")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FacebookEndpointRoleTest {

    @Autowired
    MockMvc mvc;

    @Test
    @DisplayName("UTC-FB-056: Customer cannot use Facebook POS APIs (403)")
    void customerCannotUseSocialPosApis() throws Exception {
        var customer = user("khach").roles("CUSTOMER");

        mvc.perform(get("/api/facebook/webhook/conversations").with(customer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/facebook/webhook/address-check").param("address", "12 Nguyễn Trãi").with(customer))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/facebook/webhook/order").with(customer).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"detailId\":1,\"quantity\":1}]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("UTC-FB-057: Owner and family member pass authorization")
    void ownerAndFamilyMemberPassAuthorization() throws Exception {
        // Địa chỉ trống: service trả 400 ADDRESS_REQUIRED trước khi gọi bản đồ -> chỉ kiểm tra lớp phân quyền
        for (String role : new String[] {"OWNER", "FAMILY_MEMBER"}) {
            mvc.perform(get("/api/facebook/webhook/address-check").param("address", " ")
                            .with(user("nv").roles(role)))
                    .andExpect(result -> {
                        assertNotEquals(401, result.getResponse().getStatus());
                        assertNotEquals(403, result.getResponse().getStatus());
                    });
        }
    }
}
