package com.sia.analyzer.github;

/**
 * One version of a pull request.
 *
 * @param repository owner/name
 * @param base       newest commit of the branch it will be merged into
 * @param head       newest commit of the pull request
 */
public record PullRequest(String repository, int number, String base, String head) {
}
