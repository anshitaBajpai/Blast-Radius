package com.sia.analyzer.review;

import com.sia.analyzer.impact.ImpactReport;
import com.sia.analyzer.impact.ImpactReport.Risk;

/**
 * The comment to post on a pull request.
 *
 * @param risk     the higher of the rule-based risk and the AI's: the AI can raise it, never lower it
 * @param aiNote   why the AI review is missing or partial; null when it ran normally
 */
public record PrComment(Risk risk, String markdown, ImpactReport report, AiReview ai, String aiModel,
                        String aiNote) {
}
