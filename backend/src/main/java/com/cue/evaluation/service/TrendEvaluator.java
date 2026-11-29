package com.cue.evaluation.service;

import com.cue.evaluation.dto.IdeaSnapshot;
import com.cue.evaluation.dto.ScoreChange;
import com.cue.global.ai.GeminiClient;
import com.cue.global.ai.PromptLoader;
import com.cue.score.entity.ScoreType;
import com.cue.source.dto.SourceCheckResult;
import com.cue.source.dto.SourceItem;
import com.cue.source.service.SourceTextFormat;
import com.cue.trend.dto.TrendSnapshot;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 5번째 평가 기준 {@link ScoreType#TREND}(트렌디함)를 평가한다. 아이디어의 4개 항목을 그날의 글로벌 트렌드 요약에 대입해
 * Gemini에 판단시키고 결과를 {@link ScoreChange}로 바꾼다 (트랜잭션과 무관한 호출·변환 계층).
 *
 * <p>모드는 아이디어의 TREND 평가 이력으로 가른다: {@code lastTrendId == null}이면 <b>첫 평가</b>, 아니면 현재 점수를 함께 넘기는 <b>재평가</b>다.
 * 둘 다 응답의 {@code score}(0~100)를 현재 점수와의 차이로 바꿔 기록한다. 재평가는 근거 요약이 비면 반영하지 않고, 근거 URL은 지난 평가의
 * 트렌드에 없던 새 항목만 받는다. 점수가 그대로여도 새 항목을 근거로 들었으면 남긴다.
 * 근거 요약은 300자로 자르고, 근거 URL은 그 트렌드의 항목 URL만 받아들인다.
 * 만든 {@link ScoreChange}에는 그 트렌드 id가 들어 있어 {@code evaluations.trend_id}로 연결된다.
 * 프롬프트: {@code trend-evaluation} (플레이스홀더 {@code problem, target, solution, expectation, currentTrendScore, trendSummary, trendItems, newTrendItems}).
 */
@Component
@RequiredArgsConstructor
public class TrendEvaluator {
    static final Map<String, Object> SCHEMA = Map.of(
            "type", "OBJECT",
            "properties", Map.of(
                    "score", Map.of("type", "NUMBER"),
                    "evidenceSummary", Map.of("type", "STRING"),
                    "referenceUrls", Map.of("type", "ARRAY", "items", Map.of("type", "STRING"))),
            "required", List.of("score", "evidenceSummary"));

    private final GeminiClient gemini;
    private final PromptLoader prompts;

    /**
     * @param previousUrls 지난 TREND 평가에 쓴 트렌드의 항목 URL (첫 평가면 비어 있다)
     * @return 남길 평가가 있으면 TREND 1건, 없으면 빈 목록
     */
    public List<ScoreChange> evaluate(IdeaSnapshot idea, TrendSnapshot trend, Set<String> previousUrls) {
        boolean initial = idea.lastTrendId() == null;
        BigDecimal current = idea.scores().getOrDefault(ScoreType.TREND, BigDecimal.ZERO);
        List<SourceCheckResult> fresh = initial ? trend.sources() : without(trend.sources(), previousUrls);
        JsonNode n = gemini.generateJson(prompts.render("trend-evaluation", Map.of(
                "problem", EvidenceEvaluator.nullToEmpty(idea.problem()),
                "target", EvidenceEvaluator.nullToEmpty(idea.target()),
                "solution", EvidenceEvaluator.nullToEmpty(idea.solution()),
                "expectation", EvidenceEvaluator.nullToEmpty(idea.expectation()),
                "currentTrendScore", initial ? "없음 (첫 평가)" : current.toPlainString(),
                "trendSummary", trend.summary(),
                "trendItems", lines(trend.sources(), "(항목 없음)"),
                "newTrendItems", initial ? "(첫 평가)" : lines(fresh, "(새로 올라온 항목 없음)"))), SCHEMA);

        BigDecimal score = EvidenceEvaluator.number(n.path("score"));
        if (score == null || !initial && n.path("evidenceSummary").asString("").isBlank()) {
            return List.of();
        }
        BigDecimal diff = EvidenceEvaluator.clamp(score, BigDecimal.ZERO, EvidenceEvaluator.MAX_SCORE).subtract(current);
        ScoreChange change = EvidenceEvaluator.toChange(ScoreType.TREND, diff, n, EvidenceEvaluator.indexByUrl(fresh));
        if (!initial && diff.signum() == 0 && change.references().isEmpty()) {
            return List.of(); // 새 항목의 영향이 없으면 이전 근거를 유지한다
        }
        return List.of(change.withTrendId(trend.id()).asEvidence());
    }

    private static String lines(List<SourceCheckResult> sources, String emptyText) {
        String lines = SourceTextFormat.formatSources(sources);
        return lines.isEmpty() ? emptyText : lines;
    }

    /** {@code urls}에 있는 항목을 뺀다. 항목이 남지 않는 provider는 빠진다. */
    private static List<SourceCheckResult> without(List<SourceCheckResult> sources, Set<String> urls) {
        List<SourceCheckResult> out = new ArrayList<>();
        for (SourceCheckResult r : sources) {
            List<SourceItem> items = r.items().stream().filter(i -> !urls.contains(i.url())).toList();
            if (!items.isEmpty()) {
                out.add(new SourceCheckResult(r.sourceId(), r.provider(), r.keyword(), r.status(), items,
                        r.checkedAt(), r.errorMessage()));
            }
        }
        return out;
    }
}
