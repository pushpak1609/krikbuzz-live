package com.krikbuzz.live.ai;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

public final class AiDtos {

    private AiDtos() {
    }

    public record AskQuestionRequest(
            @NotBlank(message = "Question must not be blank")
            @Size(max = 250, message = "Question must be 250 characters or fewer")
            String question
    ) {
    }

    public record AskQuestionResponse(String answer) {
    }

    public record CommentaryWsMessage(
            String type,
            String matchId,
            int ballSeq,
            String commentary,
            boolean aiGenerated
    ) {
        public static CommentaryWsMessage upgraded(String matchId, int ballSeq, String commentary) {
            return new CommentaryWsMessage("commentary", matchId, ballSeq, commentary, true);
        }
    }

    public record InningsSummaryDto(
            Long id,
            String matchId,
            int cycle,
            int innings,
            String battingTeam,
            String bowlingTeam,
            int runs,
            int wickets,
            String overs,
            String summary,
            List<String> highlights,
            String source,
            Instant createdAt
    ) {
        public static InningsSummaryDto from(InningsSummary entity) {
            return new InningsSummaryDto(
                    entity.getId(),
                    entity.getMatchId(),
                    entity.getCycle(),
                    entity.getInnings(),
                    entity.getBattingTeam(),
                    entity.getBowlingTeam(),
                    entity.getRuns(),
                    entity.getWickets(),
                    entity.getOvers(),
                    entity.getSummaryText(),
                    List.of(entity.getHighlightOne(), entity.getHighlightTwo(), entity.getHighlightThree()),
                    entity.getSource(),
                    entity.getCreatedAt()
            );
        }
    }

    public record InningsSummariesResponse(String matchId, List<InningsSummaryDto> summaries) {
    }

    public record InningsSummaryWsMessage(
            String type,
            String matchId,
            InningsSummaryDto summary
    ) {
        public static InningsSummaryWsMessage of(String matchId, InningsSummaryDto summary) {
            return new InningsSummaryWsMessage("innings_summary", matchId, summary);
        }
    }
}
