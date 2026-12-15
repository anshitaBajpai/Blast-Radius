package com.sia.analyzer.knowledge;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallenv15q.BgeSmallEnV15QuantizedEmbeddingModel;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Runs the bge-small-en-v1.5 model inside this process: no API key and nothing leaves the machine.
 * The model is loaded on first use to keep startup fast.
 */
@Component
public class LocalEmbedder implements Embedder {

    /** The prefix this model was trained with for search questions. */
    private static final String QUESTION_PREFIX = "Represent this sentence for searching relevant passages: ";

    private static final class Holder {
        static final EmbeddingModel MODEL = new BgeSmallEnV15QuantizedEmbeddingModel();
    }

    @Override
    public List<float[]> documents(List<String> texts) {
        if (texts.isEmpty()) {
            return List.of();
        }
        // One call for all texts: the model runs them in parallel, several times faster than one by one.
        return Holder.MODEL.embedAll(texts.stream().map(TextSegment::from).toList()).content().stream()
                .map(Embedding::vector)
                .toList();
    }

    @Override
    public float[] question(String text) {
        return Holder.MODEL.embed(QUESTION_PREFIX + text).content().vector();
    }
}
