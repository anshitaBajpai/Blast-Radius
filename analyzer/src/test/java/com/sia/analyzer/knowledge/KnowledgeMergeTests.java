package com.sia.analyzer.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.sia.analyzer.knowledge.KnowledgeBase.Hit;
import com.sia.analyzer.knowledge.KnowledgeDoc.Section;
import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import com.sia.analyzer.knowledge.KnowledgeRepository.Match;
import java.util.List;
import org.junit.jupiter.api.Test;

class KnowledgeMergeTests {

    @Test
    void documentFoundBothWaysBeatsOneFoundOnlyOneWay() {
        List<Hit> hits = KnowledgeBase.merge(
                List.of(match("keyword-only", "a"), match("both", "b")),
                List.of(match("meaning-only", "c"), match("both", "d")));

        assertThat(hits.getFirst().id()).isEqualTo("both");
        assertThat(hits).hasSize(3);
    }

    @Test
    void ranksCountDocumentsNotSectionsAndShowTheBestSection() {
        List<Hit> hits = KnowledgeBase.merge(
                List.of(match("x", "Fix"), match("x", "Symptoms"), match("y", "Fix")),
                List.of(match("y", "Symptoms"), match("z", "Fix"), match("x", "Diagnose")));

        Hit x = hits.stream().filter(hit -> hit.id().equals("x")).findFirst().orElseThrow();
        assertThat(x.keywordRank()).isEqualTo(1);
        assertThat(x.meaningRank()).isEqualTo(3);
        assertThat(x.section().heading()).isEqualTo("Fix");
        Hit y = hits.stream().filter(hit -> hit.id().equals("y")).findFirst().orElseThrow();
        assertThat(y.keywordRank()).isEqualTo(2);
        assertThat(y.section().heading()).isEqualTo("Symptoms");
    }

    @Test
    void searchWordsAreQuotedSoTheyAreNeverQuerySyntax() {
        assertThat(KnowledgeRepository.words("AND payment.completed: \"x\\ {y} ???"))
                .isEqualTo("\"AND\" \"payment.completed:\" \"x\" \"{y}\"");
    }

    private static Match match(String id, String heading) {
        return new Match(id, Type.RUNBOOK, id, List.of(), "", "", new Section(heading, "text"));
    }
}
