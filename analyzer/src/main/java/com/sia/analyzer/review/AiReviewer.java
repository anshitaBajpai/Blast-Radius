package com.sia.analyzer.review;

/** Asks a model to review a change. Separate from the Claude client so tests need no API key. */
public interface AiReviewer {

    /** @throws AiReviewException when no review could be produced */
    AiReview review(String systemPrompt, String userPrompt);

    String model();

    class AiReviewException extends RuntimeException {

        public AiReviewException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
