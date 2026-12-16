package com.sia.analyzer.ai;

/** Asks a model a question. Separate from the Claude client so tests need no API key. */
public interface AiClient {

    /**
     * The answer has the shape of answerType, whose JSON schema is sent along.
     *
     * @throws AiException when there is no usable answer; its message is short enough to show to users
     */
    <T> T ask(Class<T> answerType, String systemPrompt, String userPrompt);

    String model();

    class AiException extends RuntimeException {

        public AiException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
