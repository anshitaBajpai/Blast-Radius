package com.sia.analyzer.eval;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Writes eval results to target/evals, and works out what a run cost. */
public final class EvalReport {

    /** Dollars per million tokens for Claude Opus 5.5 in November 2026. Check the current prices. */
    private static final double INPUT = 4.00;
    private static final double OUTPUT = 20.00;
    private static final double CACHE_READ = 0.20;
    private static final double CACHE_WRITE = 5.00;

    private EvalReport() {
    }

    public static void write(String name, String markdown) throws IOException {
        Path file = Path.of("target", "evals", name + ".md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, markdown);
        System.out.println(markdown.lines().takeWhile(line -> !line.equals("## Details")).toList().stream()
                .reduce("", (all, line) -> all + line + "\n") + "Full report: " + file.toAbsolutePath());
    }

    public static String cost(MeterRegistry metrics) {
        double input = tokens(metrics, "input");
        double output = tokens(metrics, "output");
        double read = tokens(metrics, "cache_read");
        double write = tokens(metrics, "cache_write");
        double dollars = (input * INPUT + output * OUTPUT + read * CACHE_READ + write * CACHE_WRITE) / 1_000_000;
        return String.format(Locale.ROOT, "Tokens: %.0f input, %.0f output, %.0f read from cache, %.0f written to "
                + "cache. About $%.2f at list prices.", input, output, read, write, dollars);
    }

    private static double tokens(MeterRegistry metrics, String type) {
        return metrics.find("analyzer.ai.tokens").tag("type", type).counters().stream().mapToDouble(Counter::count).sum();
    }
}
