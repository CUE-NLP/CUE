package com.cue.evaluation.dto;

import com.cue.score.entity.ScoreType;
import java.math.BigDecimal;
import java.util.List;

/**
 * AI 평가 결과 항목 하나.
 *
 * @param trendId        TREND 평가가 근거로 쓴 글로벌 트렌드 id ({@code evaluations.trend_id}). 키워드 근거 4개 기준 평가는 null
 * @param recordWhenSame 점수가 그대로여도 평가 근거를 남길지. AI 평가기가 바뀐 자료(또는 첫·전체 평가)의 근거로 만든 항목이면 true
 */
public record ScoreChange(ScoreType type, BigDecimal difference, String evidenceSummary,
                          List<ReferenceInput> references, Long trendId, boolean recordWhenSame) {
    public ScoreChange(ScoreType type, BigDecimal difference, String evidenceSummary, List<ReferenceInput> references) {
        this(type, difference, evidenceSummary, references, null, false);
    }

    public ScoreChange withTrendId(Long id) {
        return new ScoreChange(type, difference, evidenceSummary, references, id, recordWhenSame);
    }

    /** 점수가 그대로여도 근거로 남기는 항목. */
    public ScoreChange asEvidence() {
        return new ScoreChange(type, difference, evidenceSummary, references, trendId, true);
    }
}
