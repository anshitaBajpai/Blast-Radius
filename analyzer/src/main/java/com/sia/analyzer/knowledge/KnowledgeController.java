package com.sia.analyzer.knowledge;

import com.sia.analyzer.knowledge.KnowledgeDoc.Type;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeController {

    private final KnowledgeBase knowledge;

    public KnowledgeController(KnowledgeBase knowledge) {
        this.knowledge = knowledge;
    }

    @PostMapping("/index")
    public KnowledgeBase.Indexed index() {
        return knowledge.index();
    }

    @GetMapping("/search")
    public List<KnowledgeBase.Hit> search(@RequestParam("q") String question,
                                          @RequestParam(required = false) String service,
                                          @RequestParam(required = false) String type,
                                          @RequestParam(defaultValue = "5") int limit) {
        if (question.isBlank()) {
            throw new IllegalArgumentException("q must not be empty");
        }
        if (limit < 1 || limit > 50) {
            throw new IllegalArgumentException("limit must be between 1 and 50");
        }
        return knowledge.search(question, service, type(type), limit);
    }

    private static Type type(String name) {
        return switch (name) {
            case null -> null;
            case "runbook" -> Type.RUNBOOK;
            case "incident" -> Type.INCIDENT;
            default -> throw new IllegalArgumentException("type must be runbook or incident");
        };
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> badRequest(IllegalArgumentException e) {
        return Map.of("error", e.getMessage());
    }

    @ExceptionHandler(KnowledgeBase.NotIndexedException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> notIndexed(KnowledgeBase.NotIndexedException e) {
        return Map.of("error", e.getMessage());
    }
}
