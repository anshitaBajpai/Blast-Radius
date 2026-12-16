package com.sia.analyzer.incident;

import com.sia.analyzer.impact.GitSnapshots.Commit;
import com.sia.analyzer.knowledge.KnowledgeBase.Hit;
import com.sia.analyzer.scan.DependencyMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything collected about an alert before Claude is asked.
 *
 * @param service   the affected service; null if the alert does not say
 * @param related   that service and its direct neighbours; all services if the service is unknown
 * @param documents similar runbooks and incidents, best first
 * @param texts     full text of those documents, by id
 * @param gaps      what could not be collected, as sentences
 */
record Evidence(Alert alert, String service, DependencyMap map, Set<String> related, List<Commit> commits,
                List<Hit> documents, Map<String, String> texts, List<String> gaps) {
}
