package com.cue;

import static org.junit.jupiter.api.Assertions.*;

import com.cue.global.error.ErrorCode;
import com.cue.idea.entity.Idea;
import com.cue.idea.entity.IdeaStatus;
import com.cue.idea.entity.IdeaType;
import com.cue.score.entity.Score;
import com.cue.score.entity.ScoreType;
import com.cue.source.entity.ApiProvider;
import com.cue.source.entity.Source;
import java.math.BigDecimal;
import com.cue.global.error.CustomException;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class DomainTest {
    @Test
    void 변화량을_반영하면_총점이_가중합으로_계산된다() {
        Idea idea = new Idea(null, IdeaType.IT, "p", "t", "s", "e");
        idea.getScores().forEach(s -> s.applyDifference(new BigDecimal("70")));
        idea.getScores().stream()
                .filter(s -> s.getType() == ScoreType.TECH_FEASIBILITY)
                .forEach(s -> s.applyDifference(new BigDecimal("20")));
        idea.recalculateTotal();
        assertEquals(0, new BigDecimal("74.40").compareTo(idea.getTotalScore())); // 70*(0.23+0.23+0.22+0.10) + 90*0.22
    }

    @Test
    void 점수는_0에서_100_사이로_제한된다() {
        Score s = new Idea(null, IdeaType.IT, "p", "t", "s", "e").getScores().get(0);
        s.applyDifference(new BigDecimal("150"));
        assertEquals(0, new BigDecimal("100").compareTo(s.getScore()));
        s.applyDifference(new BigDecimal("-500"));
        assertEquals(0, BigDecimal.ZERO.compareTo(s.getScore()));
    }

    @Test
    void 해시가_바뀌면_변경으로_감지한다() {
        Source src = new Source(null, ApiProvider.GITHUB, "ai tutor");
        assertFalse(src.updateHash("a"));
        assertFalse(src.updateHash("a"));
        assertTrue(src.updateHash("b"));
    }

    @Test
    void 에러코드는_중복되지_않는다() {
        long distinct = Arrays.stream(ErrorCode.values()).map(ErrorCode::getCode).collect(Collectors.toSet()).size();
        assertEquals(ErrorCode.values().length, distinct);
    }

    @Test
    void 새_아이디어의_기본_가중치는_트렌디함_10이고_합이_100이다() {
        Idea idea = new Idea(null, IdeaType.IT, "p", "t", "s", "e");
        assertEquals(java.util.List.of(23, 23, 22, 22, 10),
                idea.getScores().stream().map(s -> s.getWeight().movePointRight(2).intValueExact()).toList());
    }

    private static Map<ScoreType, Integer> weights(int a, int b, int c, int d, int e) {
        return Map.of(ScoreType.PROBLEM_IMPORTANCE, a, ScoreType.MARKET_DEMAND, b,
                ScoreType.MARKET_DIFFERENTIATION, c, ScoreType.TECH_FEASIBILITY, d, ScoreType.TREND, e);
    }

    @Test
    void 가중치_변경은_예약만_되고_다음_턴에_적용된다() {
        Idea idea = new Idea(null, IdeaType.IT, "p", "t", "s", "e");
        idea.getScores().forEach(s -> s.applyDifference(new BigDecimal("80")));
        idea.recalculateTotal(); // 80.00

        idea.reserveWeights(weights(10, 10, 10, 60, 10));
        idea.getScores().stream().filter(s -> s.getType() == ScoreType.TECH_FEASIBILITY)
                .forEach(s -> s.applyDifference(new BigDecimal("-30"))); // 50점으로 변경

        // 예약 직후: 현재 weight 그대로, pending에만 저장
        Score tech = idea.getScores().get(3);
        assertEquals(0, new BigDecimal("0.220").compareTo(tech.getWeight()));
        assertEquals(0, new BigDecimal("0.600").compareTo(tech.getPendingWeight()));

        idea.startNextTurn();
        assertEquals(0, new BigDecimal("0.600").compareTo(tech.getWeight()));
        assertNull(tech.getPendingWeight());
        idea.recalculateTotal();
        // 80*0.1*4 + 50*0.6 = 32 + 30 = 62
        assertEquals(0, new BigDecimal("62.00").compareTo(idea.getTotalScore()));
    }

    @Test
    void 가중치_합이_100이_아니거나_항목이_빠지면_거부한다() {
        Idea idea = new Idea(null, IdeaType.IT, "p", "t", "s", "e");
        assertThrows(CustomException.class, () -> idea.reserveWeights(weights(20, 20, 20, 20, 30)));
        // 예전 4개 기준 요청(TREND 없음)은 거부한다
        assertThrows(CustomException.class, () -> idea.reserveWeights(Map.of(ScoreType.PROBLEM_IMPORTANCE, 25,
                ScoreType.MARKET_DEMAND, 25, ScoreType.MARKET_DIFFERENTIATION, 25, ScoreType.TECH_FEASIBILITY, 25)));
        assertThrows(CustomException.class, () -> idea.reserveWeights(weights(-10, 40, 40, 20, 10)));
        assertThrows(CustomException.class, () -> idea.reserveWeights(Map.of(ScoreType.MARKET_DEMAND, 100)));
        assertThrows(CustomException.class, () -> idea.reserveWeights(null));
    }

    @Test
    void 아이디어_네_항목이_모두_채워져야_ACTIVE_하나라도_비면_HOLD() {
        assertEquals(IdeaStatus.ACTIVE, new Idea(null, IdeaType.IT, "p", "t", "s", "e").getStatus());
        assertEquals(IdeaStatus.HOLD, new Idea(null, IdeaType.IT, "p", "t", "s", null).getStatus());
        assertEquals(IdeaStatus.HOLD, new Idea(null, IdeaType.IT, "p", "  ", "s", "e").getStatus());
    }

    @Test
    void 수정하면_상태를_다시_판단한다() {
        Idea idea = new Idea(null, IdeaType.IT, "p", "t", "s", null);
        idea.edit(null, null, null, "e"); // null은 유지, 빈 항목을 채움
        assertEquals(IdeaStatus.ACTIVE, idea.getStatus());
        assertEquals("p", idea.getProblem());

        idea.edit(null, "", null, null); // 빈 문자열은 비움
        assertEquals(IdeaStatus.HOLD, idea.getStatus());
        assertNull(idea.getTarget());
    }

    @Test
    void 확인하지_않은_새_평가가_있을_때만_새_변화로_본다() {
        Idea idea = new Idea(null, IdeaType.IT, "p", "t", "s", "e");
        assertFalse(idea.hasNewChange()); // 평가 없음

        idea.recordEvaluation(new BigDecimal("3"), java.time.LocalDateTime.now());
        assertTrue(idea.hasNewChange());

        idea.markChecked();
        assertFalse(idea.hasNewChange());

        idea.recordEvaluation(new BigDecimal("-1"), java.time.LocalDateTime.now().plusSeconds(1));
        assertTrue(idea.hasNewChange());
    }
}
