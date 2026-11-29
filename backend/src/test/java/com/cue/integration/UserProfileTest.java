package com.cue.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/** 내 정보 수정(닉네임). (Docker 필요) */
class UserProfileTest extends PostgresIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;

    private String login(String email) throws Exception {
        mvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"처음\",\"email\":\"" + email + "\",\"password\":\"password123\"}"))
                .andExpect(status().isCreated());
        String res = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"password123\"}"))
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + mapper.readTree(res).get("data").get("accessToken").asString();
    }

    @Test
    void 닉네임만_바꾸고_이메일과_비밀번호는_그대로다() throws Exception {
        String token = login("rename@cue.com");
        String other = login("rename-other@cue.com");
        String before = jdbc.queryForObject("select password_hash from users where email = 'rename@cue.com'", String.class);

        mvc.perform(patch("/api/users/me").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"  새 이름  \",\"email\":\"hacked@cue.com\",\"password\":\"changed999\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("새 이름"))
                .andExpect(jsonPath("$.data.email").value("rename@cue.com"));

        mvc.perform(get("/api/users/me").header("Authorization", token))
                .andExpect(jsonPath("$.data.nickname").value("새 이름"));
        mvc.perform(get("/api/users/me").header("Authorization", other))
                .andExpect(jsonPath("$.data.nickname").value("처음"));
        assertEquals(before, jdbc.queryForObject("select password_hash from users where email = 'rename@cue.com'", String.class));
    }

    @Test
    void 비었거나_50자를_넘는_닉네임은_G004() throws Exception {
        String token = login("rename-bad@cue.com");
        for (String body : new String[] {"{}", "{\"nickname\":\"\"}", "{\"nickname\":\"   \"}", "{\"nickname\":\"\u3000\"}",
                "{\"nickname\":\"" + "가".repeat(51) + "\"}"}) {
            mvc.perform(patch("/api/users/me").header("Authorization", token)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("G004"));
        }
        mvc.perform(patch("/api/users/me").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"" + "가".repeat(50) + "\"}")).andExpect(status().isOk());
    }
}
