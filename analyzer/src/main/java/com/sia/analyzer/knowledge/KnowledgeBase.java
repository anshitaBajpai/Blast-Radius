package com.sia.analyzer.knowledge;

import com.sia.analyzer.knowledge.KnowledgeDoc.Section;
import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import com.sia.analyzer.knowledge.KnowledgeRepository.Filter;
import com.sia.analyzer.knowledge.KnowledgeRepository.Match;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Indexes the runbooks and incidents, and searches them by words and by meaning at the same time. */
@Service
public class KnowledgeBase {

    /**
     * A document that matched.
     *
     * @param keywordRank position in the keyword results, starting at 1; null if it shares no words
     * @param meaningRank position in the results by meaning, starting at 1
     * @param section     the best matching section
     */
    public record Hit(String id, Type type, String title, List<String> services, String date, String severity,
                      Integer keywordRank, Integer meaningRank, Section section) {

        /**
         * Reciprocal rank fusion: each list adds 1 / (60 + rank). It uses positions because keyword and
         * vector scores are on different scales. 60 is the usual constant.
         */
        double score() {
            return part(keywordRank) + part(meaningRank);
        }

        private static double part(Integer rank) {
            return rank == null ? 0 : 1.0 / (60 + rank);
        }
    }

    public record Indexed(int documents, int sections) {
    }

    public static class NotIndexedException extends RuntimeException {
        NotIndexedException() {
            super("The knowledge base is empty. Run POST /api/knowledge/index first.");
        }
    }

    private final KnowledgeLoader loader;
    private final Embedder embedder;
    private final KnowledgeRepository repository;
    private final Path root;

    public KnowledgeBase(KnowledgeLoader loader, Embedder embedder, KnowledgeRepository repository,
                         @Value("${analyzer.knowledge.root}") Path root) {
        this.loader = loader;
        this.embedder = embedder;
        this.repository = repository;
        this.root = root;
    }

    /** Rereads all files and replaces what was indexed before. */
    public Indexed index() {
        List<KnowledgeDoc> docs = loader.load(root);
        List<String> texts = new ArrayList<>();
        for (KnowledgeDoc doc : docs) {
            for (Section section : doc.sections()) {
                texts.add(doc.title() + "\n" + section.heading() + "\n" + section.text());
            }
        }
        List<float[]> vectors = embedder.documents(texts);
        repository.createIndex();
        repository.replace(docs, vectors);
        return new Indexed(docs.size(), texts.size());
    }

    /**
     * Best matches first.
     *
     * @param service if set, only documents about this service or one it depends on, since a service
     *                often fails because of something upstream
     * @param type    null for both runbooks and incidents
     */
    public List<Hit> search(String question, String service, Type type, int limit) {
        if (repository.isEmpty()) {
            throw new NotIndexedException();
        }
        Filter filter = new Filter(service == null ? List.of() : repository.withDependencies(service), type);
        return merge(repository.byKeyword(question, filter),
                repository.byMeaning(embedder.question(question), filter)).stream().limit(limit).toList();
    }

    /** Merges two lists of sections into one list of documents. */
    static List<Hit> merge(List<Match> byKeyword, List<Match> byMeaning) {
        Map<String, Match> keyword = bestSections(byKeyword);
        Map<String, Match> meaning = bestSections(byMeaning);
        List<String> keywordOrder = List.copyOf(keyword.keySet());
        List<String> meaningOrder = List.copyOf(meaning.keySet());

        Map<String, Match> all = new LinkedHashMap<>(meaning);
        keyword.forEach(all::putIfAbsent);
        return all.values().stream()
                .map(match -> {
                    Integer keywordRank = rank(keywordOrder, match.id());
                    Integer meaningRank = rank(meaningOrder, match.id());
                    boolean keywordIsBetter = keywordRank != null
                            && (meaningRank == null || keywordRank < meaningRank);
                    Match best = keywordIsBetter ? keyword.get(match.id()) : match;
                    return new Hit(best.id(), best.type(), best.title(), best.services(), best.date(),
                            best.severity(), keywordRank, meaningRank, best.section());
                })
                .sorted(Comparator.comparingDouble(Hit::score).reversed())
                .toList();
    }

    /** Keeps the first, so highest ranked, section of each document, in order. */
    private static Map<String, Match> bestSections(List<Match> matches) {
        Map<String, Match> best = new LinkedHashMap<>();
        matches.forEach(match -> best.putIfAbsent(match.id(), match));
        return best;
    }

    private static Integer rank(List<String> order, String id) {
        int index = order.indexOf(id);
        return index < 0 ? null : index + 1;
    }
}
