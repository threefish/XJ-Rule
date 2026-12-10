/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.custom.CredentialsManager;
import cn.xjbpm.rule.engine.runtime.model.credentials.GitCredential;
import cn.xjbpm.rule.properties.RuleProperties;
import io.modelcontextprotocol.spec.McpSchema;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.internal.storage.file.WindowCache;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.storage.file.WindowCacheConfig;
import org.eclipse.jgit.transport.URIish;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * GitToolHandlerTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class GitToolHandlerTest {

    @TempDir
    Path tempDir;

    private final CredentialsManager credentialsManager = mock(CredentialsManager.class);

    @AfterEach
    void releaseGitHandles() {
        WindowCache.reconfigure(new WindowCacheConfig());
    }

    @Test
    void statusReportsBranchAndChanges() throws Exception {
        Path repo = seedRepo("status-repo", "initial");
        Files.writeString(repo.resolve("file1.txt"), "modified\n");
        Files.writeString(repo.resolve("untracked.txt"), "new\n");

        JSONObject response = ok(handler(), "status", "repo", "status-repo");

        assertTrue(response.getBoolean("success"));
        assertEquals("status", response.getString("action"));
        assertEquals("status-repo", response.getString("repo"));
        assertEquals("main", response.getString("branch"));
        assertFalse(response.getBoolean("clean"));
        assertEquals("file1.txt", response.getJSONObject("unstaged")
                .getJSONArray("modified").getString(0));
        assertEquals("untracked.txt", response.getJSONArray("untracked").getString(0));
        assertEquals(0, response.getInt("ahead"));
        assertEquals(0, response.getInt("behind"));
    }

    @Test
    void diffReturnsChangesAndSupportsStagedMode() throws Exception {
        Path repo = seedRepo("diff-repo", "initial");
        Files.writeString(repo.resolve("file1.txt"), "initial\nmore\n");

        JSONObject unstaged = ok(handler(), "diff", "repo", "diff-repo");
        assertFalse(unstaged.getBoolean("staged"));
        assertEquals(1, unstaged.getInt("fileCount"));
        assertTrue(unstaged.getString("diff").contains("+more"));

        try (Git git = Git.open(repo.toFile())) {
            git.add().addFilepattern("file1.txt").call();
        }

        JSONObject afterStage = ok(handler(), "diff", "repo", "diff-repo");
        assertEquals(0, afterStage.getInt("fileCount"));

        JSONObject staged = ok(handler(), "diff", "repo", "diff-repo", "staged", true);
        assertTrue(staged.getBoolean("staged"));
        assertEquals(1, staged.getInt("fileCount"));
        assertTrue(staged.getString("diff").contains("+more"));
    }

    @Test
    void logReturnsCommitsAndHonorsMaxCount() throws Exception {
        seedRepo("log-repo", "first", "second", "third");

        JSONObject response = ok(handler(), "log", "repo", "log-repo", "maxCount", 2);

        assertEquals(2, response.getInt("count"));
        JSONArray commits = response.getJSONArray("commits");
        assertEquals("third", commits.getJSONObject(0).getString("subject"));
        assertEquals("seed", commits.getJSONObject(0).getString("author"));
        assertEquals("seed@example.com", commits.getJSONObject(0).getString("email"));
        assertEquals(7, commits.getJSONObject(0).getString("shortId").length());
        assertFalse(commits.getJSONObject(0).getString("time").isBlank());
    }

    @Test
    void showReturnsCommitMetadataAndDiff() throws Exception {
        seedRepo("show-repo", "first", "second");

        JSONObject response = ok(handler(), "show", "repo", "show-repo", "ref", "HEAD");

        JSONObject commit = response.getJSONObject("commit");
        assertEquals("second", commit.getString("subject"));
        assertEquals("second", commit.getString("message").trim());
        assertEquals(1, response.getInt("fileCount"));
        assertTrue(response.getString("diff").contains("+second"));

        String error = error(handler(), "show", "repo", "show-repo", "ref", "no-such-ref");
        assertTrue(error.contains("找不到引用"), error);
    }

    @Test
    void branchesListsLocalBranchesAndCurrent() throws Exception {
        Path repo = seedRepo("branches-repo", "initial");
        try (Git git = Git.open(repo.toFile())) {
            git.branchCreate().setName("feature").call();
        }

        JSONObject response = ok(handler(), "branches", "repo", "branches-repo");

        assertEquals("main", response.getString("current"));
        List<String> local = toStringList(response.getJSONArray("local"));
        assertTrue(local.contains("main"), local.toString());
        assertTrue(local.contains("feature"), local.toString());
    }

    @Test
    void initAddCommitProducesCleanRepository() throws Exception {
        GitToolHandler handler = handler();

        JSONObject init = ok(handler, "init", "repo", "new-repo");
        assertEquals("main", init.getString("branch"));
        Path repo = workspace().resolve("new-repo");
        assertTrue(Files.exists(repo.resolve(".git")));

        Files.writeString(repo.resolve("a.txt"), "hello\n");

        JSONObject add = ok(handler, "add", "repo", "new-repo");
        assertTrue(toStringList(add.getJSONArray("staged")).contains("a.txt"));

        JSONObject commit = ok(handler, "commit", "repo", "new-repo", "message", "add a.txt");
        assertFalse(commit.getString("commitId").isBlank());
        assertEquals(7, commit.getString("shortId").length());
        assertEquals("main", commit.getString("branch"));

        JSONObject status = ok(handler, "status", "repo", "new-repo");
        assertTrue(status.getBoolean("clean"));

        JSONObject log = ok(handler, "log", "repo", "new-repo");
        assertEquals(1, log.getInt("count"));
        assertEquals("add a.txt", log.getJSONArray("commits").getJSONObject(0).getString("subject"));
    }

    @Test
    void commitWithoutChangesFails() throws Exception {
        GitToolHandler handler = handler();
        ok(handler, "init", "repo", "empty-repo");

        String error = error(handler, "commit", "repo", "empty-repo", "message", "nothing to commit");

        assertTrue(error.contains("没有可提交的变更"), error);
    }

    @Test
    void checkoutCreatesAndSwitchesBranch() throws Exception {
        seedRepo("checkout-repo", "initial");

        JSONObject response = ok(handler(), "checkout", "repo", "checkout-repo",
                "branch", "feature", "create", true);

        assertEquals("feature", response.getString("branch"));
        assertEquals("main", response.getString("previousBranch"));
    }

    @Test
    void commitUsesFallbackIdentityWhenRepositoryHasNoUserConfig() throws Exception {
        Path repo = seedRepo("identity-repo", "initial");
        try (Git git = Git.open(repo.toFile())) {
            StoredConfig config = git.getRepository().getConfig();
            config.setString("user", null, "name", "");
            config.setString("user", null, "email", "");
            config.save();
        }
        Files.writeString(repo.resolve("identity.txt"), "content\n");

        GitToolHandler handler = handler();
        ok(handler, "add", "repo", "identity-repo");
        ok(handler, "commit", "repo", "identity-repo", "message", "identity");

        try (Git git = Git.open(repo.toFile()); RevWalk walk = new RevWalk(git.getRepository())) {
            RevCommit commit = walk.parseCommit(git.getRepository().resolve("HEAD"));
            PersonIdent author = commit.getAuthorIdent();
            assertEquals("xj-rule-agent", author.getName());
            assertEquals("xj-rule-agent@localhost", author.getEmailAddress());
        }
    }

    @Test
    void commitUsesCredentialAuthorIdentity() throws Exception {
        Path repo = seedRepo("credential-repo", "initial");
        try (Git git = Git.open(repo.toFile())) {
            StoredConfig config = git.getRepository().getConfig();
            config.setString("user", null, "name", "repo-user");
            config.setString("user", null, "email", "repo@example.com");
            config.save();
        }
        Files.writeString(repo.resolve("credential.txt"), "content\n");

        GitCredential credential = new GitCredential();
        credential.setAuthorName("credential-agent");
        credential.setAuthorEmail("credential@example.com");
        when(credentialsManager.getGitCredential("7")).thenReturn(credential);

        GitToolHandler handler = handler();
        ok(handler, "add", "repo", "credential-repo");
        ok(handler, "commit", "repo", "credential-repo", "message", "credential identity",
                "credentialId", "7");

        try (Git git = Git.open(repo.toFile()); RevWalk walk = new RevWalk(git.getRepository())) {
            RevCommit commit = walk.parseCommit(git.getRepository().resolve("HEAD"));
            PersonIdent author = commit.getAuthorIdent();
            assertEquals("credential-agent", author.getName());
            assertEquals("credential@example.com", author.getEmailAddress());
        }
    }

    @Test
    void cloneCommitPushAndPullFastForward() throws Exception {
        Path bare = tempDir.resolve("bare.git");
        try (Git ignored = Git.init().setBare(true).setDirectory(bare.toFile())
                .setInitialBranch("main").call()) {
            // 空裸仓库作为远端
        }
        Path seed = seedRepo("seed", "initial");
        try (Git git = Git.open(seed.toFile())) {
            git.remoteAdd().setName("origin").setUri(new URIish(bare.toUri().toString())).call();
            git.push().setRemote("origin").add("refs/heads/main:refs/heads/main").call();
        }

        GitToolHandler handler = handler(true);
        String remoteUrl = bare.toUri().toString();

        JSONObject clone1 = ok(handler, "clone", "repo", "clone1", "remoteUrl", remoteUrl);
        assertEquals("main", clone1.getString("branch"));
        assertFalse(clone1.getString("commitId").isBlank());
        JSONObject clone2 = ok(handler, "clone", "repo", "clone2", "remoteUrl", remoteUrl);
        assertEquals(clone1.getString("commitId"), clone2.getString("commitId"));

        Files.writeString(workspace().resolve("clone1/work.txt"), "one\n");
        ok(handler, "add", "repo", "clone1");
        JSONObject committed = ok(handler, "commit", "repo", "clone1", "message", "from clone1");
        JSONObject push = ok(handler, "push", "repo", "clone1");

        assertEquals(0, push.getInt("rejected"));
        assertEquals("OK", push.getJSONArray("results").getJSONObject(0).getString("status"));
        try (Repository bareRepository = new FileRepositoryBuilder()
                .setGitDir(bare.toFile()).setMustExist(true).build()) {
            assertEquals(committed.getString("commitId"),
                    bareRepository.resolve("refs/heads/main").name());
        }

        JSONObject fetched = ok(handler, "fetch", "repo", "clone2");
        assertEquals(1, fetched.getJSONArray("updates").length());

        JSONObject pull = ok(handler, "pull", "repo", "clone2");
        assertEquals("FAST_FORWARD", pull.getString("mergeStatus"));
        assertTrue(pull.getBoolean("updated"));
        assertEquals(committed.getString("commitId"), pull.getString("commitId"));
    }

    @Test
    void remoteUrlValidationRejectsUnsafeAddresses() {
        assertThrows(IllegalArgumentException.class,
                () -> GitToolHandler.validateRemoteUrl("ftp://example.com/repo.git", false));
        assertThrows(IllegalArgumentException.class,
                () -> GitToolHandler.validateRemoteUrl("git://example.com/repo.git", false));
        assertThrows(IllegalArgumentException.class,
                () -> GitToolHandler.validateRemoteUrl("https://user:secret@example.com/repo.git", false));
        assertThrows(IllegalArgumentException.class,
                () -> GitToolHandler.validateRemoteUrl("file:///tmp/repo.git", false));
        assertThrows(IllegalArgumentException.class,
                () -> GitToolHandler.validateRemoteUrl("C:/local/repo", false));
        assertThrows(IllegalArgumentException.class,
                () -> GitToolHandler.validateRemoteUrl("/tmp/repo", false));

        assertDoesNotThrow(() -> GitToolHandler.validateRemoteUrl("https://example.com/repo.git", false));
        assertDoesNotThrow(() -> GitToolHandler.validateRemoteUrl("ssh://git@example.com:22/repo.git", false));
        assertDoesNotThrow(() -> GitToolHandler.validateRemoteUrl("git@github.com:org/repo.git", false));
        assertDoesNotThrow(() -> GitToolHandler.validateRemoteUrl("file:///tmp/repo.git", true));
    }

    @Test
    void rejectsRepoAndPathsOutsideWorkspace() throws Exception {
        seedRepo("sandbox-repo", "initial");
        GitToolHandler handler = handler();

        String traversal = error(handler, "status", "repo", "../outside");
        assertTrue(traversal.contains("..") || traversal.contains("工作区"), traversal);

        String absoluteWindows = error(handler, "status", "repo", "C:/outside");
        assertTrue(absoluteWindows.contains("相对路径"), absoluteWindows);

        String absoluteUnix = error(handler, "status", "repo", "/etc");
        assertTrue(absoluteUnix.contains("相对路径"), absoluteUnix);

        String pathTraversal = error(handler, "diff", "repo", "sandbox-repo",
                "paths", List.of("../secret"));
        assertTrue(pathTraversal.contains(".."), pathTraversal);

        String cloneEscape = error(handler(true), "clone", "repo", "../escape",
                "remoteUrl", "https://example.com/repo.git");
        assertTrue(cloneEscape.contains("..") || cloneEscape.contains("工作区"), cloneEscape);
    }

    @Test
    void rejectsNonGitDirectory() throws Exception {
        Files.createDirectories(workspace().resolve("plain-dir"));

        String error = error(handler(), "status", "repo", "plain-dir");

        assertTrue(error.contains("不是 Git 仓库"), error);
    }

    @Test
    void diffTruncatesLongOutput() throws Exception {
        GitToolHandler handler = handler();
        Path repo = seedRepo("truncate-repo", "initial");
        Files.writeString(repo.resolve("file1.txt"), "initial\n" + "x".repeat(25000) + "\n");

        JSONObject response = ok(handler, "diff", "repo", "truncate-repo");

        assertTrue(response.getBoolean("truncated"));
        assertTrue(response.getString("diff").contains("已截断"));
    }

    private GitToolHandler handler() {
        return handler(false);
    }

    private GitToolHandler handler(boolean allowLocalRemote) {
        return new GitToolHandler(ruleProperties(), credentialsManager, allowLocalRemote);
    }

    private RuleProperties ruleProperties() {
        RuleProperties properties = new RuleProperties();
        properties.setAttachmentPath(tempDir.resolve("attachments").toString());
        return properties;
    }

    @Test
    void workspaceUsesChatDirectory() throws Exception {
        GitToolHandler handler = handler();

        JSONObject response = ok(handler, "init", "repo", "chat-repo");

        assertEquals("chat-repo", response.getString("repo"));
        assertTrue(Files.exists(tempDir.resolve("attachments/chat/chat-repo/.git")));
    }

    private Path workspace() {
        return tempDir.resolve("attachments/chat");
    }

    private Path seedRepo(String name, String... commitMessages) throws Exception {
        Path dir = workspace().resolve(name);
        Files.createDirectories(dir);
        try (Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("main").call()) {
            int index = 1;
            for (String message : commitMessages) {
                Files.writeString(dir.resolve("file" + index + ".txt"), message + "\n");
                git.add().addFilepattern(".").call();
                git.commit().setMessage(message).setAuthor("seed", "seed@example.com").call();
                index++;
            }
        }
        return dir;
    }

    private McpSchema.CallToolResult execute(GitToolHandler handler, String action, Object... keyValues) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("action", action);
        for (int i = 0; i < keyValues.length; i += 2) {
            args.put((String) keyValues[i], keyValues[i + 1]);
        }
        return handler.executeGit(null, args);
    }

    private JSONObject ok(GitToolHandler handler, String action, Object... keyValues) {
        McpSchema.CallToolResult result = execute(handler, action, keyValues);
        String text = text(result);
        assertFalse(Boolean.TRUE.equals(result.isError()), text);
        return new JSONObject(text);
    }

    private String error(GitToolHandler handler, String action, Object... keyValues) {
        McpSchema.CallToolResult result = execute(handler, action, keyValues);
        String text = text(result);
        assertTrue(Boolean.TRUE.equals(result.isError()), text);
        return text;
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    private static List<String> toStringList(JSONArray array) {
        List<String> result = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            result.add(array.getString(i));
        }
        return result;
    }
}
