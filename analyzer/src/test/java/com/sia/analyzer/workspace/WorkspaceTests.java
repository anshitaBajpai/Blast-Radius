package com.sia.analyzer.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sia.analyzer.impact.GitSnapshots;
import com.sia.analyzer.impact.GitSnapshots.Commit;
import com.sia.analyzer.scan.DependencyMap;
import com.sia.analyzer.scan.DependencyScanner;
import com.sia.analyzer.workspace.Workspace.Status;
import com.sia.analyzer.workspace.WorkspaceProperties.Repository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every demo service in a repository of its own, as most companies keep them. */
class WorkspaceTests {

    private static final String EVENT = "src/main/java/com/demo/payment/messaging/PaymentCompletedEvent.java";

    @TempDir
    Path folder;

    private ServiceRepos github;

    @BeforeEach
    void start() throws Exception {
        github = new ServiceRepos(folder.resolve("github"));
    }

    private Workspace workspace(List<Repository> repositories) {
        return new Workspace(new WorkspaceProperties(folder.resolve("workspace"), null, repositories),
                Path.of("not used"), "", new GitSnapshots(), new DependencyScanner());
    }

    private List<Repository> everyService() {
        return ServiceRepos.SERVICES.stream().map(service -> new Repository(github.url(service), null, null, null))
                .toList();
    }

    @Test
    void clonesEveryRepositoryAndMapsTheLinksBetweenThem() {
        Workspace workspace = workspace(everyService());
        workspace.refresh();
        DependencyMap map = workspace.scan();

        assertThat(map.services()).containsExactlyInAnyOrderElementsOf(ServiceRepos.SERVICES);
        assertThat(map.calls()).anySatisfy(call -> {
            assertThat(call.from()).isEqualTo("order-service");
            assertThat(call.to()).isEqualTo("payment-service");
        });
        assertThat(map.consumes()).anySatisfy(consumes -> {
            assertThat(consumes.service()).isEqualTo("notification-service");
            assertThat(consumes.topic()).isEqualTo("payment.completed");
        });
        assertThat(map.unresolved()).isEmpty();
        assertThat(workspace.status()).hasSize(4).allSatisfy(status -> {
            assertThat(status.commit()).isNotBlank();
            assertThat(status.error()).isNull();
        });
    }

    @Test
    void picksUpNewCommitsWhenRefreshed() throws Exception {
        Workspace workspace = workspace(everyService());
        workspace.refresh();
        Path clone = folder.resolve("workspace/payment-service").resolve(EVENT);
        github.replace("payment-service", EVENT, "BigDecimal amount", "BigDecimal total");
        String commit = github.commit("payment-service", "Rename amount", null);

        assertThat(clone).content().contains("amount");
        workspace.refresh();
        assertThat(clone).content().contains("total");
        assertThat(workspace.status()).filteredOn(status -> status.name().equals("payment-service"))
                .singleElement().extracting(Status::commit).satisfies(hash -> assertThat(commit).startsWith(hash));
    }

    @Test
    void readsServicesFromAFolderInsideARepositoryAndFromAnotherBranch() throws Exception {
        github.create("platform", "services", "inventory-service", "order-service");
        github.git("platform", "checkout", "-q", "-b", "release");
        github.replace("platform", "services/order-service/src/main/resources/application.yml",
                "name: order-service", "name: checkout-service");
        github.commit("platform", "Rename the service", null);
        github.git("platform", "checkout", "-q", "main");

        List<Repository> repositories = new ArrayList<>(List.of(
                new Repository(github.url("platform"), "shop", "services", "release"),
                new Repository(github.url("payment-service"), null, null, null)));
        Workspace workspace = workspace(repositories);
        workspace.refresh();

        assertThat(workspace.scan().services())
                .containsExactlyInAnyOrder("inventory-service", "checkout-service", "payment-service");
        assertThat(folder.resolve("workspace/shop/services")).isDirectory();
    }

    @Test
    void aRepositoryThatCannotBeClonedDoesNotStopTheOthers() {
        List<Repository> repositories = new ArrayList<>(everyService());
        repositories.add(new Repository(folder.resolve("github/acme/missing").toString(), null, null, null));
        repositories.add(new Repository(github.url("order-service"), "wrong-path", "no/such/folder", null));
        Workspace workspace = workspace(repositories);
        workspace.refresh();

        assertThat(workspace.scan().services()).hasSize(4);
        assertThat(workspace.status()).filteredOn(status -> status.error() != null).extracting(Status::name)
                .containsExactlyInAnyOrder("missing", "wrong-path");
    }

    @Test
    void refusesSettingsThatCouldReachOutsideTheWorkspace() {
        String url = github.url("payment-service");
        assertThatThrownBy(() -> workspace(List.of(new Repository(url, null, "../../elsewhere", null))))
                .hasMessageContaining("leaves the repository");
        assertThatThrownBy(() -> workspace(List.of(new Repository(url, "../x", null, null))))
                .hasMessageContaining("not usable");
        assertThatThrownBy(() -> workspace(List.of(new Repository(url, null, null, null),
                new Repository(github.url("order-service"), "Payment-Service", null, null))))
                .hasMessageContaining("used twice");
        assertThatThrownBy(() -> workspace(List.of(new Repository(url, null, null, "--upload-pack=x"))))
                .hasMessageContaining("Not a branch name");
        assertThatThrownBy(() -> workspace(List.of(new Repository("--upload-pack=x", "x", null, null))))
                .hasMessageContaining("no url");
    }

    @Test
    void recentCommitsComeFromTheLinkedRepositoriesOnlyNewestFirst() throws Exception {
        github.replace("payment-service", EVENT, "BigDecimal amount", "BigDecimal total");
        github.commit("payment-service", "Rename amount", "2026-12-01T10:00:00Z");
        github.replace("inventory-service", "src/main/resources/application.yml", "spring:", "# a comment\nspring:");
        github.commit("inventory-service", "Unrelated", "2026-12-01T11:00:00Z");
        github.replace("notification-service", "src/main/resources/application.yml", "spring:", "# a comment\nspring:");
        github.commit("notification-service", "Tidy up", "2026-12-01T12:00:00Z");
        Workspace workspace = workspace(everyService());
        workspace.refresh();

        List<Commit> commits = workspace.recentCommits(Set.of("payment-service", "notification-service"),
                Instant.parse("2026-01-01T00:00:00Z"), 10);
        assertThat(commits).extracting(Commit::subject).containsExactly("Tidy up", "Rename amount");
        assertThat(commits).extracting(Commit::repository).containsExactly("notification-service", "payment-service");
        assertThat(workspace.recentCommits(Set.of("payment-service", "notification-service"),
                Instant.parse("2026-01-01T00:00:00Z"), 1)).hasSize(1);
    }

    @Test
    void namesTheRepositoryWhenThereAreSeveral() {
        Workspace workspace = workspace(everyService());
        assertThat(workspace.repository("Payment-Service").name()).isEqualTo("payment-service");
        assertThatThrownBy(() -> workspace.repository(null)).hasMessageContaining("say which one");
        assertThatThrownBy(() -> workspace.repository("billing")).hasMessageContaining("Unknown repository");
        assertThat(workspace.forGitHub("acme/order-service")).isPresent();
        assertThat(workspace.forGitHub("evil/order-service")).isEmpty();
        assertThat(workspace.forGitHub("acme/order-service/../x")).isEmpty();
    }

    @Test
    void theTokenIsOnlyUsedForThatRepositoryOverHttps() {
        String url = "https://github.com/acme/payment-service.git";
        assertThat(Workspace.environment(url, "secret"))
                .containsEntry("GIT_CONFIG_KEY_0", "http." + url + ".extraheader")
                .hasEntrySatisfying("GIT_CONFIG_VALUE_0", value -> assertThat(value).startsWith("Authorization: basic "));
        assertThat(Workspace.environment("http://github.com/acme/x.git", "secret")).isEmpty();
        assertThat(Workspace.environment("C:/repos/x", "secret")).isEmpty();
        assertThat(Workspace.environment(url, "")).isEmpty();
    }

    @Test
    void oneFolderOnDiskStillWorksAsBefore() {
        Workspace workspace = Workspace.local(Path.of("../demo-services"));
        assertThat(workspace.managed()).isFalse();
        assertThat(workspace.repository(null).name()).isEqualTo("local");
        assertThat(workspace.scan().services()).containsExactlyInAnyOrderElementsOf(ServiceRepos.SERVICES);
        assertThat(Files.exists(folder.resolve("workspace"))).isFalse();
    }
}
