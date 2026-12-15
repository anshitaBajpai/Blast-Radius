package com.sia.analyzer.knowledge;

import java.util.List;

/** Turns text into a vector, so that texts with similar meaning get similar vectors. */
public interface Embedder {

    /** One vector per text, in the same order. */
    List<float[]> documents(List<String> texts);

    /** Separate from {@link #documents} because the model expects questions to be marked as such. */
    float[] question(String text);
}
