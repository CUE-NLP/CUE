package com.cue.score.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

/**
 * 평가 기준 5개. 앞 4개는 아이디어 키워드로 모은 "근거 자료"로 판단하고, {@link #TREND}는 아이디어와 무관한
 * 글로벌 트렌드(하루 1회 수집)로 판단한다.
 */
@Schema(description = "평가 항목(5개). PROBLEM_IMPORTANCE=문제 중요성, MARKET_DEMAND=시장 수요, MARKET_DIFFERENTIATION=시장 차별성, TECH_FEASIBILITY=기술적 실현 가능성, TREND=트렌디함(글로벌 트렌드와의 접점)")
public enum ScoreType {
    PROBLEM_IMPORTANCE("0.230"),
    MARKET_DEMAND("0.230"),
    MARKET_DIFFERENTIATION("0.220"),
    TECH_FEASIBILITY("0.220"),
    /** 트렌디함: 글로벌 트렌드(Hacker News·GitHub·Hugging Face 급상승)와 아이디어의 맞닿음. */
    TREND("0.100");

    private final BigDecimal defaultWeight;

    ScoreType(String defaultWeight) {
        this.defaultWeight = new BigDecimal(defaultWeight);
    }

    /** 키워드 근거 자료로 평가하는 기준(= TREND 제외 4개). */
    public static final List<ScoreType> EVIDENCE_TYPES =
            Arrays.stream(values()).filter(t -> t != TREND).toList();

    /** 새 아이디어의 기본 가중치(합 1.000): 문제 중요성·시장 수요 23%, 차별성·실현 가능성 22%, 트렌디함 10%. */
    public BigDecimal defaultWeight() {
        return defaultWeight;
    }
}
