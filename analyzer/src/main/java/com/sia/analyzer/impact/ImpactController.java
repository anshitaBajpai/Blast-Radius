package com.sia.analyzer.impact;

import com.sia.analyzer.review.PrComment;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Without head, compares base with the files on disk. repository is needed when there are several. */
@RestController
@RequestMapping("/api/impact")
public class ImpactController {

    private final ImpactService impact;

    public ImpactController(ImpactService impact) {
        this.impact = impact;
    }

    @GetMapping
    public ImpactReport impact(@RequestParam(required = false) String repository,
                               @RequestParam(defaultValue = "HEAD") String base,
                               @RequestParam(required = false) String head) {
        return impact.report(repository, base, head);
    }

    @GetMapping("/comment")
    public PrComment comment(@RequestParam(required = false) String repository,
                             @RequestParam(defaultValue = "HEAD") String base,
                             @RequestParam(required = false) String head) {
        return impact.comment(repository, base, head);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> badRequest(IllegalArgumentException e) {
        return Map.of("error", e.getMessage());
    }
}
