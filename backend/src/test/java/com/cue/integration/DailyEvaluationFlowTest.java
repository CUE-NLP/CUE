package com.cue.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cue.evaluation.service.DailyEvaluationBatch;
import com.cue.evaluation.service.EvaluationScheduler;
import com.cue.global.ai.GeminiClient;
import com.cue.source.dto.SourceCheckResult;
import com.cue.source.dto.SourceItem;
import com.cue.source.entity.ApiProvider;
import com.cue.source.service.SourceCheckService;
import com.cue.trend.dto.TrendSnapshot;
import com.cue.trend.service.GlobalTrendService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/** 일일 재평가 파이프라인 통합 테스트. Gemini와 외부 자료 조회만 목으로 바꾸고 DB·서비스·API는 실제로 쓴다. (Docker 필요) */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {"spring.docker.compose.enabled=false", "cue.gemini.enabled=false",
        "cue.evaluation.enabled=false", "cue.evaluation.delay-ms=0", "cue.evaluation.auto-on-save=false"})
class DailyEvaluationFlowTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationContext context;
    @Autowired DailyEvaluationBatch batch;
    @MockitoBean GeminiClient gemini;
    @MockitoBean SourceCheckService sourceCheck;
    @MockitoBean com.cue.source.service.SourceExcerptService sourceExcerpt;
    @MockitoBean GlobalTrendService globalTrend;

    private static final String FULL = "{\"problem\":\"개발 질문이 흩어져 있다\",\"target\":\"주니어 개발자\","
            + "\"solution\":\"질문 정리 도구\",\"expectation\":\"시간 절약\"}";
    private static final String INITIAL = "{\"scores\":["
            + "{\"type\":\"PROBLEM_IMPORTANCE\",\"score\":70,\"evidenceSummary\":\"문제가 크다\"},"
            + "{\"type\":\"MARKET_DEMAND\",\"score\":60,\"evidenceSummary\":\"수요가 있다\"},"
            + "{\"type\":\"MARKET_DIFFERENTIATION\",\"score\":40,\"evidenceSummary\":\"경쟁이 많다\"},"
            + "{\"type\":\"TECH_FEASIBILITY\",\"score\":80,\"evidenceSummary\":\"구현 가능\"}]}";

    /** TREND 평가 응답 (첫 평가·재평가 모두 score를 읽는다). */
    private static final String TREND_REPLY = "{\"score\":65,\"evidenceSummary\":\"에이전트 흐름과 맞닿아 있다\","
            + "\"referenceUrls\":[\"https://news.ycombinator.com/item?id=1\",\"https://not-in-trend.test/x\"]}";
    private String trendReply = TREND_REPLY;

    /** trends에 실제 행을 넣고 그 행을 가리키는 스냅샷을 만든다 (evaluations.trend_id FK 때문에 실제 행이 필요하다). */
    private TrendSnapshot newTrend(String summary) {
        Long id = jdbc.queryForObject("insert into trends (summary, providers, content_hash) values (?, 'HACKER_NEWS', ?) returning id",
                Long.class, summary, "hash-" + System.nanoTime());
        return new TrendSnapshot(id, summary, LocalDateTime.now(), List.of(SourceCheckResult.changed(null, ApiProvider.HACKER_NEWS, "",
                List.of(new SourceItem("Agents everywhere", "https://news.ycombinator.com/item?id=1", "항목 요약", "2026-06-01", "points=900")),
                LocalDateTime.now())));
    }

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE users, trends RESTART IDENTITY CASCADE");
        org.mockito.Mockito.reset(gemini, sourceCheck, sourceExcerpt, globalTrend);
        trendReply = TREND_REPLY;
        when(globalTrend.today()).thenReturn(newTrend("에이전트 도구가 뜬다"));
        when(gemini.available()).thenReturn(true);
        when(sourceCheck.checkAll(anyLong())).thenReturn(List.of());
        when(sourceExcerpt.excerpt(any())).thenAnswer(inv -> inv.getArgument(0)); // 원문 발췌는 AI를 부르지 않는다
        // 프롬프트에 따라 응답 선택: 초기 평가 / 재평가 / 트렌드 요약
        when(gemini.generateJson(anyString(), anyMap())).thenAnswer(inv -> {
            Map<?, ?> props = (Map<?, ?>) ((Map<?, ?>) inv.getArgument(1)).get("properties");
            if (props.containsKey("scores")) return mapper.readTree(INITIAL);
            if (props.containsKey("score")) return mapper.readTree(trendReply);
            if (props.containsKey("changes")) return mapper.readTree(
                    "{\"changes\":[{\"type\":\"MARKET_DEMAND\",\"score\":95,\"evidenceSummary\":\"관심이 급증했다\","
                            + "\"referenceUrls\":[\"https://github.com/a/b\"]},"
                            + "{\"type\":\"TECH_FEASIBILITY\",\"score\":77,\"evidenceSummary\":\"성숙도 하락\"}]}");
            return mapper.readTree("{\"summary\":\"에이전트 도구가 늘고 있다\"}");
        });
    }

    private String signUpAndLogin(String email) throws Exception {
        mvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"kj\",\"email\":\"" + email + "\",\"password\":\"password123\"}"));
        String res = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"password123\"}"))
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + mapper.readTree(res).get("data").get("accessToken").asString();
    }

    private long createIdea(String token, String body) throws Exception {
        String res = mvc.perform(post("/api/ideas").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(res).get("data").get("id").asLong();
    }

    @Autowired com.cue.evaluation.service.IdeaEvaluationPipeline dailyEvaluation;

    /** 파이프라인을 직접(동기로) 실행하고 {status, changed, idea} 형태로 돌려준다. 비동기 API는 AsyncEvaluationFlowTest에서 본다. */
    private tools.jackson.databind.JsonNode evaluate(String token, long id) throws Exception {
        nextDay();
        var run = dailyEvaluation.evaluate(id);
        var out = mapper.createObjectNode();
        out.put("status", run.status().name());
        out.put("changed", run.changed());
        out.set("idea", mapper.readTree(mvc.perform(get("/api/ideas/" + id).header("Authorization", token))
                .andReturn().getResponse().getContentAsString()).get("data"));
        return out;
    }

    /** 지난 평가를 하루 전 일로 만든다 (평가는 아이디어마다 하루에 한 번). */
    private void nextDay() {
        jdbc.update("update ideas set evaluated_on = evaluated_on - 1");
    }

    private com.cue.global.error.ErrorCode evaluateFailure(long id) {
        nextDay();
        return assertThrows(com.cue.global.error.CustomException.class, () -> dailyEvaluation.evaluate(id)).getErrorCode();
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private int evaluationCount(long ideaId) {
        return count("select count(*) from evaluations e join scores s on s.id = e.score_id where s.idea_id = ?", ideaId);
    }

    private static SourceCheckResult changed() {
        return SourceCheckResult.changed(1L, ApiProvider.GITHUB, "agent",
                List.of(new SourceItem("a/b", "https://github.com/a/b", "desc")), LocalDateTime.now());
    }

    // ===== 첫 평가 / 변경 없음 =====

    @Test
    void 점수가_없는_ACTIVE_아이디어는_자료_변화가_없어도_초기_평가로_점수를_채우고_이후엔_변경_없음() throws Exception {
        String token = signUpAndLogin("first@cue.com");
        long id = createIdea(token, FULL);

        var first = evaluate(token, id);
        assertEquals("EVALUATED", first.get("status").asString());
        assertTrue(first.get("changed").asBoolean());
        // 70*0.23 + 60*0.23 + 40*0.22 + 80*0.22 + 65*0.10 = 62.8 — 4개 기준(키워드 근거) + TREND 첫 평가
        assertEquals(62.8, first.get("idea").get("totalScore").asDouble());
        assertTrue(first.get("idea").get("hasNewChange").asBoolean());
        assertEquals(5, evaluationCount(id));                       // 기준마다 0 → 점수로의 변화가 평가 행으로 남는다
        assertEquals(1, count("select count(*) from idea_score_histories where idea_id = ?", id)); // 하루 평가는 이력 1행
        assertFalse(jdbc.queryForObject("select needs_full_evaluation from ideas where id = ?", Boolean.class, id));
        // TREND 평가만 그날 트렌드 행에 연결되고, 근거 URL은 트렌드 항목에 있는 것만 남는다
        Long trendId = jdbc.queryForObject("select id from trends", Long.class);
        assertEquals(trendId, jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id));
        assertEquals(1, count("select count(*) from evaluations where trend_id is not null"));
        assertEquals(trendId, jdbc.queryForObject("select e.trend_id from evaluations e join scores s on s.id = e.score_id "
                + "where s.type = 'TREND' and s.idea_id = ?", Long.class, id));
        assertEquals(List.of("https://news.ycombinator.com/item?id=1"), jdbc.queryForList(
                "select r.url from evaluation_references r join evaluations e on e.id = r.evaluation_id "
                        + "join scores s on s.id = e.score_id where s.type = 'TREND'", String.class));

        // 두 번째: 자료 변화 없음 → Gemini 추가 호출·평가·날짜 갱신 없음
        var lastAt = first.get("idea").get("lastEvaluatedAt").asString();
        clearInvocations(gemini);
        var second = evaluate(token, id);
        assertEquals("NO_CHANGE", second.get("status").asString());
        assertFalse(second.get("changed").asBoolean());
        assertEquals(lastAt, second.get("idea").get("lastEvaluatedAt").asString());
        verify(gemini, never()).generateJson(anyString(), anyMap());
        assertEquals(5, evaluationCount(id));
        assertEquals(1, count("select count(*) from idea_score_histories where idea_id = ?", id));
    }

    @Test
    void 내용을_수정하면_다음_평가에서_전체_재평가가_다시_일어난다() throws Exception {
        String token = signUpAndLogin("edit@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id);
        assertFalse(jdbc.queryForObject("select needs_full_evaluation from ideas where id = ?", Boolean.class, id));

        mvc.perform(patch("/api/ideas/" + id).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"solution\":\"완전히 다른 해결\"}")).andExpect(status().isOk());
        assertTrue(jdbc.queryForObject("select needs_full_evaluation from ideas where id = ?", Boolean.class, id));

        assertNull(jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id)); // TREND도 첫 평가부터 다시

        clearInvocations(gemini);
        var again = evaluate(token, id);
        assertEquals("EVALUATED", again.get("status").asString());
        assertFalse(again.get("changed").asBoolean()); // 같은 점수를 돌려줬으므로 점수 변화 없음
        verify(gemini, times(2)).generateJson(anyString(), anyMap()); // 4개 기준 초기 평가 1 + TREND 초기 평가 1
        assertNotNull(jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id));
        assertEquals(10, evaluationCount(id)); // 새 내용으로 다시 평가한 근거는 점수가 같아도 남는다
        assertFalse(jdbc.queryForObject("select needs_full_evaluation from ideas where id = ?", Boolean.class, id));
    }

    // ===== 하루 한 번 =====

    @Test
    void 같은_날에는_배치가_자료_조회도_평가도_다시_하지_않고_다음_날_다시_평가한다() throws Exception {
        String token = signUpAndLogin("once@cue.com");
        long id = createIdea(token, FULL);
        batch.runAll();
        clearInvocations(sourceCheck, gemini);
        when(sourceCheck.checkAll(id)).thenReturn(List.of(changed()));

        batch.runAll();

        verify(sourceCheck, never()).checkAll(anyLong());
        verify(gemini, never()).generateJson(anyString(), anyMap());

        nextDay();
        batch.runAll();
        verify(sourceCheck).checkAll(id);
        verify(gemini).generateJson(anyString(), anyMap());
    }

    @Test
    void 첫_TREND_평가를_못_한_날은_마친_것으로_치지_않아_같은_날_다시_평가할_수_있다() throws Exception {
        String token = signUpAndLogin("notrend@cue.com");
        long id = createIdea(token, FULL);
        TrendSnapshot trend = globalTrend.today();
        when(globalTrend.today()).thenReturn(null);
        dailyEvaluation.evaluate(id);
        assertNull(jdbc.queryForObject("select evaluated_on from ideas where id = ?", java.sql.Date.class, id));

        when(globalTrend.today()).thenReturn(trend);
        dailyEvaluation.evaluate(id);

        assertNotNull(jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id));
        assertNotNull(jdbc.queryForObject("select evaluated_on from ideas where id = ?", java.sql.Date.class, id));
    }

    // ===== 자료 변화 → 재평가 =====

    @Test
    void 근거_자료가_바뀌면_4개_기준만_점수를_다시_매기고_트렌드와는_연결하지_않는다() throws Exception {
        String token = signUpAndLogin("change@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id); // 초기 평가: 70/60/40/80

        when(sourceCheck.checkAll(id)).thenReturn(List.of(changed()));
        var result = evaluate(token, id);

        assertEquals("EVALUATED", result.get("status").asString());
        assertTrue(result.get("changed").asBoolean());
        var scores = result.get("idea").get("scores");
        double demand = 0, tech = 0;
        for (var s : scores) {
            if (s.get("type").asString().equals("MARKET_DEMAND")) demand = s.get("score").asDouble();
            if (s.get("type").asString().equals("TECH_FEASIBILITY")) tech = s.get("score").asDouble();
        }
        assertEquals(95.0, demand); // 60 → 95 (변화 폭 제한 없음)
        assertEquals(77.0, tech);   // 80 → 77

        assertEquals(1, count("select count(*) from evaluations where trend_id is not null")); // 첫 평가의 TREND 1건뿐, 키워드 근거 평가는 연결 없음
        assertEquals(2, count("select count(*) from idea_score_histories where idea_id = ?", id));
        verify(gemini, times(3)).generateJson(anyString(), anyMap()); // 첫 평가(A·B) 2회 + 재평가는 A만 1회 (소스 요약은 목)
        
        mvc.perform(get("/api/ideas/" + id + "/evaluations").header("Authorization", token))
                .andExpect(jsonPath("$.data.items[?(@.scoreType=='MARKET_DEMAND' && @.difference==35.0)].references[0].url")
                        .value("https://github.com/a/b"));
    }

    @Test
    void Gemini가_실패하면_해시를_되돌리고_아무것도_기록하지_않으며_전체_평가_플래그는_유지된다() throws Exception {
        String token = signUpAndLogin("fail@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id);
        when(sourceCheck.checkAll(id)).thenReturn(List.of(changed()));
        doThrow(new com.cue.global.error.CustomException(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR))
                .when(gemini).generateJson(anyString(), anyMap());

        assertEquals(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR, evaluateFailure(id));

        verify(sourceCheck).restoreHash(eq(1L), any(), any());
        assertEquals(5, evaluationCount(id));
    }

    // ===== 글로벌 트렌드(TREND) 평가 =====

    private double trendScore(tools.jackson.databind.JsonNode idea) {
        for (var s : idea.get("scores")) {
            if (s.get("type").asString().equals("TREND")) return s.get("score").asDouble();
        }
        throw new AssertionError("TREND 점수 없음");
    }

    @Test
    void 새_트렌드가_오면_TREND만_점수를_다시_매기고_새_트렌드에_연결한다() throws Exception {
        String token = signUpAndLogin("trend@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id); // TREND 65
        ageLastTrend(id, 5); // 재평가 최소 간격(1일)이 지난 트렌드

        TrendSnapshot next = newTrend("새로운 흐름");
        when(globalTrend.today()).thenReturn(next);
        trendReply = TREND_REPLY.replace("65", "90");
        clearInvocations(gemini);
        var result = evaluate(token, id);

        assertEquals("EVALUATED", result.get("status").asString());
        assertTrue(result.get("changed").asBoolean());
        assertEquals(90.0, trendScore(result.get("idea"))); // 65 → 90
        verify(gemini, times(1)).generateJson(anyString(), anyMap()); // 4개 기준(A)은 호출하지 않는다
        assertEquals(6, evaluationCount(id));
        assertEquals(next.id(), jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id));
        assertEquals(next.id(), jdbc.queryForObject("select e.trend_id from evaluations e join scores s on s.id = e.score_id "
                + "where s.type = 'TREND' and s.idea_id = ? order by e.id desc limit 1", Long.class, id));
        assertEquals(2, count("select count(*) from idea_score_histories where idea_id = ?", id));

        // 같은 트렌드로는 다시 호출하지 않는다
        clearInvocations(gemini);
        assertEquals("NO_CHANGE", evaluate(token, id).get("status").asString());
        verify(gemini, never()).generateJson(anyString(), anyMap());
    }

    /** 아이디어가 마지막으로 TREND 평가에 쓴 트렌드의 생성일을 {@code days}일 앞으로 당긴다. */
    private void ageLastTrend(long ideaId, int days) {
        jdbc.update("update trends set created_at = created_at - make_interval(days => ?) where id = (select last_trend_id from ideas where id = ?)",
                days, ideaId);
    }

    @Test
    void 재평가_최소_간격_안의_새_트렌드는_TREND를_다시_평가하지_않고_간격이_지난_트렌드로는_평가한다() throws Exception {
        String token = signUpAndLogin("cadence@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id); // TREND 첫 평가 (바로)
        Long firstTrendId = jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id);
        assertEquals(5, evaluationCount(id));

        // 방금 만든 트렌드와 같은 날의 새 트렌드: 간격(1일) 안이라 호출하지 않는다 (완료 표시도 그대로)
        when(globalTrend.today()).thenReturn(newTrend("같은 날 새 흐름"));
        clearInvocations(gemini);
        assertEquals("NO_CHANGE", evaluate(token, id).get("status").asString());
        verify(gemini, never()).generateJson(anyString(), anyMap());
        assertEquals(firstTrendId, jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id));

        // 마지막 평가에 쓴 트렌드가 5일 전이 되면 다음 트렌드로 재평가한다
        ageLastTrend(id, 5);
        TrendSnapshot later = newTrend("며칠 뒤 새 흐름");
        when(globalTrend.today()).thenReturn(later);
        trendReply = TREND_REPLY.replace("65", "70");
        assertEquals("EVALUATED", evaluate(token, id).get("status").asString());
        assertEquals(later.id(), jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id));
    }

    @Test
    void TREND_평가가_실패해도_키워드_근거_평가는_저장되고_다음_실행에서_TREND만_다시_한다() throws Exception {
        String token = signUpAndLogin("trendfail@cue.com");
        long id = createIdea(token, FULL);
        doAnswer(inv -> {
            Map<?, ?> props = (Map<?, ?>) ((Map<?, ?>) inv.getArgument(1)).get("properties");
            if (props.containsKey("score")) throw new com.cue.global.error.CustomException(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR);
            return mapper.readTree(INITIAL);
        }).when(gemini).generateJson(anyString(), anyMap());

        assertEquals(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR, evaluateFailure(id));

        assertEquals(4, evaluationCount(id)); // 4개 기준은 저장됨
        assertFalse(jdbc.queryForObject("select needs_full_evaluation from ideas where id = ?", Boolean.class, id));
        assertNull(jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id)); // TREND는 아직

        doAnswer(inv -> mapper.readTree(trendReply)).when(gemini).generateJson(anyString(), anyMap());
        clearInvocations(gemini);
        var retry = evaluate(token, id);
        verify(gemini, times(1)).generateJson(anyString(), anyMap()); // A는 끝났으니 TREND 호출만
        assertEquals(65.0, trendScore(retry.get("idea")));
        assertEquals(5, evaluationCount(id));
    }

    @Test
    void 키워드_근거_평가가_실패해도_TREND_평가는_저장되고_실패한_쪽은_다음에_다시_한다() throws Exception {
        String token = signUpAndLogin("evidencefail@cue.com");
        long id = createIdea(token, FULL);
        doAnswer(inv -> {
            Map<?, ?> props = (Map<?, ?>) ((Map<?, ?>) inv.getArgument(1)).get("properties");
            if (props.containsKey("scores")) throw new com.cue.global.error.CustomException(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR);
            return mapper.readTree(trendReply);
        }).when(gemini).generateJson(anyString(), anyMap());

        assertEquals(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR, evaluateFailure(id));

        assertEquals(1, evaluationCount(id)); // TREND만 저장됨
        assertTrue(jdbc.queryForObject("select needs_full_evaluation from ideas where id = ?", Boolean.class, id)); // A는 재시도 대상
        assertNotNull(jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id));
    }

    @Test
    void 글로벌_트렌드를_만들지_못한_날은_TREND_평가를_건너뛰고_키워드_근거만_평가한다() throws Exception {
        String token = signUpAndLogin("notrend@cue.com");
        long id = createIdea(token, FULL);
        when(globalTrend.today()).thenReturn(null);

        var result = evaluate(token, id);
        assertEquals("EVALUATED", result.get("status").asString());
        assertEquals(4, evaluationCount(id));
        assertNull(jdbc.queryForObject("select last_trend_id from ideas where id = ?", Long.class, id));

        // 트렌드도 없고 키워드 자료 변화도 없으면 아무것도 하지 않는다
        clearInvocations(gemini);
        assertEquals("NO_CHANGE", evaluate(token, id).get("status").asString());
        verify(gemini, never()).generateJson(anyString(), anyMap());
    }

    // ===== 가중치 예약 =====

    @Test
    void 예약된_가중치는_평가_턴_시작에_적용되고_총점이_바뀌면_이력_스냅샷만_남긴다() throws Exception {
        String token = signUpAndLogin("weight@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id); // 총점 62.8, 이력 1건
        String lastAt = mapper.readTree(mvc.perform(get("/api/ideas/" + id).header("Authorization", token))
                .andReturn().getResponse().getContentAsString()).get("data").get("lastEvaluatedAt").asString();

        mvc.perform(patch("/api/ideas/" + id + "/weights").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"weights\":{\"PROBLEM_IMPORTANCE\":100,\"MARKET_DEMAND\":0,"
                                + "\"MARKET_DIFFERENTIATION\":0,\"TECH_FEASIBILITY\":0,\"TREND\":0}}"))
                .andExpect(status().isOk());

        var result = evaluate(token, id); // 자료 변화 없음
        assertEquals("NO_CHANGE", result.get("status").asString());
        assertEquals(70.0, result.get("idea").get("totalScore").asDouble());
        assertEquals(lastAt, result.get("idea").get("lastEvaluatedAt").asString()); // 평가가 아니므로 날짜는 그대로
        assertEquals(5, evaluationCount(id));
        assertEquals(2, count("select count(*) from idea_score_histories where idea_id = ?", id));
        mvc.perform(get("/api/ideas/" + id + "/history").header("Authorization", token))
                .andExpect(jsonPath("$.data.items[1].totalScore").value(70.0))
                .andExpect(jsonPath("$.data.items[1].totalDifference").value(7.2));
    }

    // ===== 수동 API 권한·에러 =====

    @Test
    void 수동_평가_API는_인증과_소유자_보류_상태를_검사한다() throws Exception {
        mvc.perform(post("/api/ideas/1/evaluate"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("A006"));

        String owner = signUpAndLogin("owner@cue.com");
        String other = signUpAndLogin("other@cue.com");
        long id = createIdea(owner, FULL);
        long hold = createIdea(owner, "{\"problem\":\"p\",\"target\":\"t\"}");

        mvc.perform(post("/api/ideas/" + id + "/evaluate").header("Authorization", other))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("I002"));
        mvc.perform(post("/api/ideas/999999/evaluate").header("Authorization", owner))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("I001"));
        mvc.perform(post("/api/ideas/" + hold + "/evaluate").header("Authorization", owner))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("I004"));
        verify(gemini, never()).generateJson(anyString(), anyMap());
    }

    @Test
    void Gemini를_쓸_수_없으면_E001이고_아무것도_기록하지_않는다() throws Exception {
        String token = signUpAndLogin("noai@cue.com");
        long id = createIdea(token, FULL);
        when(gemini.available()).thenReturn(false);

        mvc.perform(post("/api/ideas/" + id + "/evaluate").header("Authorization", token))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("E001"));
        assertEquals(0, evaluationCount(id));
        verify(sourceCheck, never()).checkAll(anyLong());
    }

    // ===== 사용자 요청 재평가 =====

    @Test
    void 사용자_요청도_자료와_트렌드가_그대로면_AI를_부르지_않고_이력만_남기며_그날을_마친다() throws Exception {
        String token = signUpAndLogin("requested@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id);
        ageHistory();
        nextDay();
        clearInvocations(gemini);

        assertEquals("NO_CHANGE", dailyEvaluation.evaluate(id, true).status().name());

        verify(gemini, never()).generateJson(anyString(), anyMap());
        assertEquals(2, historyCount(id));
        assertEquals(5, evaluationCount(id));
        mvc.perform(post("/api/ideas/" + id + "/evaluate").header("Authorization", token))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("E007"));
    }

    @Test
    void 자료가_바뀌었는데_점수가_같아도_그_시각의_평가_근거와_이력이_남는다() throws Exception {
        String token = signUpAndLogin("samescore@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id); // 70/60/40/80
        mvc.perform(post("/api/ideas/" + id + "/check").header("Authorization", token)).andExpect(status().isOk());
        when(sourceCheck.checkAll(id)).thenReturn(List.of(changed()));
        doAnswer(inv -> mapper.readTree("{\"changes\":[{\"type\":\"MARKET_DEMAND\",\"score\":60,"
                + "\"evidenceSummary\":\"새 저장소가 수요를 확인해 줘요\",\"referenceUrls\":[\"https://github.com/a/b\"]}]}"))
                .when(gemini).generateJson(anyString(), anyMap());
        ageHistory();
        nextDay();

        assertFalse(dailyEvaluation.evaluate(id, true).changed()); // 점수는 그대로

        assertEquals(6, evaluationCount(id));
        assertEquals(2, historyCount(id));
        assertEquals(1, count("select count(*) from evaluations e join idea_score_histories h on h.evaluated_at = e.created_at "
                + "where h.idea_id = ? and e.difference = 0", id)); // 근거와 이력은 같은 시각
        mvc.perform(get("/api/ideas/" + id + "/evaluations").header("Authorization", token))
                .andExpect(jsonPath("$.data.items[0].difference").value(0.0))
                .andExpect(jsonPath("$.data.items[0].scoreAfter").value(60.0))
                .andExpect(jsonPath("$.data.items[0].references[0].url").value("https://github.com/a/b"));
        mvc.perform(get("/api/ideas/" + id).header("Authorization", token))
                .andExpect(jsonPath("$.data.hasNewChange").value(false));
    }

    @Test
    void 오늘_평가를_마친_아이디어의_수동_요청은_E007이고_수정하면_다시_할_수_있다() throws Exception {
        String token = signUpAndLogin("limit@cue.com");
        long id = createIdea(token, FULL);
        batch.runAll(); // 새벽 평가도 하루 한 번에 들어간다

        mvc.perform(post("/api/ideas/" + id + "/evaluate").header("Authorization", token))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("E007"));
        clearInvocations(gemini);
        assertEquals("NO_CHANGE", dailyEvaluation.evaluate(id, true).status().name());
        verify(gemini, never()).generateJson(anyString(), anyMap());

        mvc.perform(patch("/api/ideas/" + id).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"solution\":\"다른 해결\"}")).andExpect(status().isOk());
        assertEquals("EVALUATED", dailyEvaluation.evaluate(id).status().name());
    }

    @Test
    void 바뀐_것이_없는_새벽_확인은_오늘_평가로_치지_않아_사용자가_한_번_요청할_수_있다() throws Exception {
        String token = signUpAndLogin("idle@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id);
        nextDay();
        clearInvocations(gemini);

        batch.runAll(); // 자료·트렌드 그대로
        verify(gemini, never()).generateJson(anyString(), anyMap());

        mvc.perform(post("/api/ideas/" + id + "/evaluate").header("Authorization", token)).andExpect(status().isAccepted());
    }

    // ===== 날짜별 이력 =====

    /** 지금까지의 이력을 하루 전 일로 만든다. */
    private void ageHistory() {
        jdbc.update("update idea_score_histories set evaluated_at = evaluated_at - interval '2 days'");
    }

    private int historyCount(long ideaId) {
        return count("select count(*) from idea_score_histories where idea_id = ?", ideaId);
    }

    @Test
    void 확인한_날은_점수가_같아도_이력을_하루_한_건_남기고_알림은_켜지_않는다() throws Exception {
        String token = signUpAndLogin("same@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id);
        mvc.perform(post("/api/ideas/" + id + "/check").header("Authorization", token)).andExpect(status().isOk());
        ageHistory();
        nextDay();

        dailyEvaluation.evaluate(id);
        dailyEvaluation.evaluate(id);

        assertEquals(2, historyCount(id)); // 같은 날은 한 건
        assertEquals(5, evaluationCount(id));
        mvc.perform(get("/api/ideas/" + id + "/history").header("Authorization", token))
                .andExpect(jsonPath("$.data.items[1].totalScore").value(62.8))
                .andExpect(jsonPath("$.data.items[1].totalDifference").value(0.0));
        mvc.perform(get("/api/ideas/" + id).header("Authorization", token))
                .andExpect(jsonPath("$.data.hasNewChange").value(false));
    }

    @Test
    void 바뀐_것이_없는_새벽_평가도_그날_이력을_남긴다() throws Exception {
        String token = signUpAndLogin("quiet@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id);
        ageHistory();
        nextDay();
        clearInvocations(gemini);

        batch.runAll();

        verify(gemini, never()).generateJson(anyString(), anyMap());
        assertEquals(2, historyCount(id));
    }

    @Test
    void 평가가_실패하거나_첫_평가_전이면_이력을_남기지_않는다() throws Exception {
        String token = signUpAndLogin("nohistory@cue.com");
        long id = createIdea(token, FULL);
        doThrow(new com.cue.global.error.CustomException(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR))
                .when(gemini).generateJson(anyString(), anyMap());

        assertEquals(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR, evaluateFailure(id));

        assertEquals(0, historyCount(id));
    }

    @Test
    void 모든_자료_조회가_실패한_사용자_요청은_실패로_알리고_이력을_남기지_않는다() throws Exception {
        String token = signUpAndLogin("allfail@cue.com");
        long id = createIdea(token, FULL);
        evaluate(token, id);
        ageHistory();
        nextDay();
        when(sourceCheck.checkAll(id)).thenReturn(List.of(
                SourceCheckResult.failed(1L, ApiProvider.GITHUB, "agent", "실패")));

        assertEquals(com.cue.global.error.ErrorCode.EXTERNAL_SERVER_ERROR,
                assertThrows(com.cue.global.error.CustomException.class, () -> dailyEvaluation.evaluate(id, true)).getErrorCode());
        assertEquals("NO_CHANGE", dailyEvaluation.evaluate(id).status().name()); // 배치는 조용히 넘어간다
        assertEquals(1, historyCount(id));
    }

    // ===== 배치 =====

    @Test
    void 배치는_HOLD를_제외하고_한_아이디어가_실패해도_다음을_계속한다() throws Exception {
        String token = signUpAndLogin("batch@cue.com");
        long bad = createIdea(token, FULL);
        long hold = createIdea(token, "{\"problem\":\"p\",\"target\":\"t\"}");
        long good = createIdea(token, FULL);
        when(sourceCheck.checkAll(bad)).thenThrow(new IllegalStateException("boom"));

        DailyEvaluationBatch.Summary summary = batch.runAll();

        assertEquals(new DailyEvaluationBatch.Summary(2, 1, 1, 0, 1), summary);
        verify(sourceCheck, never()).checkAll(hold);
        assertEquals(5, evaluationCount(good));
        assertEquals(0, evaluationCount(bad));
        assertEquals(0, evaluationCount(hold));
    }

    @Test
    void 배치는_Gemini를_쓸_수_없으면_아무것도_하지_않는다() throws Exception {
        String token = signUpAndLogin("batchnoai@cue.com");
        long id = createIdea(token, FULL);
        when(gemini.available()).thenReturn(false);

        assertEquals(new DailyEvaluationBatch.Summary(1, 0, 0, 0, 1), batch.runAll());
        verify(sourceCheck, never()).checkAll(anyLong());
        assertEquals(0, evaluationCount(id));
    }

    @Test
    void 스케줄러는_enabled가_false면_빈으로_등록되지_않는다() {
        assertEquals(0, context.getBeanNamesForType(EvaluationScheduler.class).length);
    }
}
