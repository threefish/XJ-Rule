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

import cn.xjbpm.rule.common.utils.http.SsrfValidator;
import cn.xjbpm.rule.custom.CredentialsManager;
import cn.xjbpm.rule.engine.runtime.model.credentials.GitCredential;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.properties.RuleProperties;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.CheckoutCommand;
import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.FetchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ListBranchCommand;
import org.eclipse.jgit.api.LogCommand;
import org.eclipse.jgit.api.MergeCommand;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.PullCommand;
import org.eclipse.jgit.api.PullResult;
import org.eclipse.jgit.api.PushCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.TransportCommand;
import org.eclipse.jgit.api.errors.CheckoutConflictException;
import org.eclipse.jgit.api.errors.InvalidRemoteException;
import org.eclipse.jgit.api.errors.NoHeadException;
import org.eclipse.jgit.api.errors.RefAlreadyExistsException;
import org.eclipse.jgit.api.errors.RefNotFoundException;
import org.eclipse.jgit.api.errors.WrongRepositoryStateException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.dircache.DirCacheIterator;
import org.eclipse.jgit.errors.LockFailedException;
import org.eclipse.jgit.errors.NoRemoteRepositoryException;
import org.eclipse.jgit.errors.RepositoryNotFoundException;
import org.eclipse.jgit.errors.TransportException;
import org.eclipse.jgit.internal.storage.file.WindowCache;
import org.eclipse.jgit.lib.BranchTrackingStatus;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.WindowCacheConfig;
import org.eclipse.jgit.transport.FetchResult;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.TrackingRefUpdate;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.filter.PathFilterGroup;
import org.eclipse.jgit.treewalk.filter.TreeFilter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 内置 Git 工具处理器
 * <p>
 * 仅供聊天对话使用，工作区固定为聊天目录（rule.attachmentPath/chat），
 * 仅允许操作工作区内的仓库，全部通过 JGit API 执行，不拼接 shell 命令。
 * 不提供 reset/clean/rebase/merge/force push 等破坏性操作。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class GitToolHandler {

    private static final Set<String> ACTIONS = Set.of(
            "status", "diff", "log", "show", "branches",
            "add", "commit", "checkout", "init", "clone", "fetch", "pull", "push");

    private static final String ACTION_LIST = String.join(", ", ACTIONS.stream().sorted().toList());

    private static final Pattern WINDOWS_ABSOLUTE = Pattern.compile("^[A-Za-z]:[\\\\/].*");
    private static final Pattern SCP_LIKE = Pattern.compile("^([^@/:\\s]+)@([A-Za-z0-9._-]+):(.+)$");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");

    private static final int MAX_PATHS = 100;
    private static final int MAX_DIFF_ENTRIES = 200;
    private static final int MAX_COMMIT_MESSAGE_LENGTH = 2000;
    private static final int MAX_REF_LENGTH = 200;
    private static final int SHORT_ID_LENGTH = 7;
    private static final int MAX_REMOTE_NAME_LENGTH = 100;
    private static final int MAX_OUTPUT_CHARS = 20000;
    private static final int MAX_LOG_COUNT = 50;
    private static final int REMOTE_TIMEOUT_SECONDS = 30;
    private static final String DEFAULT_AUTHOR_NAME = "xj-rule-agent";
    private static final String DEFAULT_AUTHOR_EMAIL = "xj-rule-agent@localhost";

    private static final Map<String, ReentrantLock> REPO_LOCKS = new ConcurrentHashMap<>();

    private final RuleProperties ruleProperties;
    private final CredentialsManager credentialsManager;
    private final boolean allowLocalRemote;

    @Autowired
    public GitToolHandler(RuleProperties ruleProperties, CredentialsManager credentialsManager) {
        this(ruleProperties, credentialsManager, false);
    }

    GitToolHandler(RuleProperties ruleProperties, CredentialsManager credentialsManager,
                   boolean allowLocalRemote) {
        this.ruleProperties = ruleProperties;
        this.credentialsManager = credentialsManager;
        this.allowLocalRemote = allowLocalRemote;
    }

    @FunctionalInterface
    interface GitAction<T> {
        T run() throws Exception;
    }

    public McpSchema.CallToolResult executeGit(McpSyncServerExchange exchange, Map<String, Object> args) {
        Map<String, Object> safeArgs = args != null ? args : Map.of();
        long start = System.currentTimeMillis();
        String actionParam = McpResponseConverter.getStringParam(safeArgs, "action");
        String action = actionParam == null ? null : actionParam.trim().toLowerCase(Locale.ROOT);
        String repoArg = McpResponseConverter.getStringParam(safeArgs, "repo");

        if (action == null || action.isBlank()) {
            return McpResponseConverter.error("action 不能为空，可选值: " + ACTION_LIST);
        }
        if (!ACTIONS.contains(action)) {
            return McpResponseConverter.error("不支持的 action: " + truncateLine(action, 50)
                    + "，可选值: " + ACTION_LIST);
        }

        try {
            Path root = prepareWorkspaceRoot();
            Map<String, Object> data;
            String repoLabel;
            if ("init".equals(action) || "clone".equals(action)) {
                String requiredRepo = requireText(safeArgs, "repo",
                        action + " 必须指定 repo（工作区内的相对目录）");
                Path target = resolveCreateTarget(root, requiredRepo);
                repoLabel = relative(root, target);
                data = locked(target, () -> "init".equals(action)
                        ? initRepo(target)
                        : cloneRepo(target, safeArgs));
            } else {
                Path repoPath = resolveExistingRepo(root, repoArg);
                repoLabel = relative(root, repoPath);
                data = locked(repoPath, () -> runInRepo(repoPath, action, safeArgs));
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("success", true);
            response.put("action", action);
            response.put("repo", repoLabel);
            response.putAll(data);
            response.put("elapsedMillis", System.currentTimeMillis() - start);
            log.info("execute_git 完成: action={}, repo={}, elapsed={}ms",
                    action, repoLabel, response.get("elapsedMillis"));
            return McpResponseConverter.success(response);
        } catch (IllegalArgumentException e) {
            log.warn("execute_git 参数错误: action={}, repo={}, reason={}",
                    action, truncateLine(repoArg, 200), e.getMessage());
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            String reason = describeGitError(e);
            log.warn("execute_git 失败: action={}, repo={}, reason={}",
                    action, truncateLine(repoArg, 200), reason);
            return McpResponseConverter.error(reason);
        }
    }

    private Map<String, Object> runInRepo(Path repoPath, String action, Map<String, Object> args) throws Exception {
        try (Git git = Git.open(repoPath.toFile())) {
            return switch (action) {
                case "status" -> status(git);
                case "diff" -> diff(git, args);
                case "log" -> log(git, args);
                case "show" -> show(git, args);
                case "branches" -> branches(git);
                case "add" -> add(git, args);
                case "commit" -> commit(git, args);
                case "checkout" -> checkout(git, args);
                case "fetch" -> fetch(git, args);
                case "pull" -> pull(git, args);
                case "push" -> push(git, args);
                default -> throw new IllegalArgumentException("不支持的 action: " + action);
            };
        }
    }

    private Map<String, Object> status(Git git) throws Exception {
        Repository repository = git.getRepository();
        Status status = git.status().call();
        String branch = repository.getBranch();

        Map<String, Object> staged = new LinkedHashMap<>();
        staged.put("added", new ArrayList<>(status.getAdded()));
        staged.put("changed", new ArrayList<>(status.getChanged()));
        staged.put("removed", new ArrayList<>(status.getRemoved()));

        Map<String, Object> unstaged = new LinkedHashMap<>();
        unstaged.put("modified", new ArrayList<>(status.getModified()));
        unstaged.put("missing", new ArrayList<>(status.getMissing()));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("branch", branch);
        data.put("clean", status.isClean());
        data.put("staged", staged);
        data.put("unstaged", unstaged);
        data.put("untracked", new ArrayList<>(status.getUntracked()));
        data.put("conflicting", new ArrayList<>(status.getConflicting()));

        BranchTrackingStatus tracking = branch == null ? null : BranchTrackingStatus.of(repository, branch);
        data.put("ahead", tracking != null ? tracking.getAheadCount() : 0);
        data.put("behind", tracking != null ? tracking.getBehindCount() : 0);
        if (tracking != null) {
            data.put("upstream", tracking.getRemoteTrackingBranch());
        }
        return data;
    }

    private Map<String, Object> diff(Git git, Map<String, Object> args) throws Exception {
        boolean staged = McpResponseConverter.getBoolParam(args, "staged", false);
        List<String> paths = parsePaths(args.get("paths"));
        TreeFilter filter = paths.isEmpty() ? null : PathFilterGroup.createFromStrings(paths);

        Repository repository = git.getRepository();
        AbstractTreeIterator oldTree;
        AbstractTreeIterator newTree;
        if (staged) {
            oldTree = headTreeParser(repository);
            newTree = new DirCacheIterator(repository.readDirCache());
        } else {
            oldTree = new DirCacheIterator(repository.readDirCache());
            newTree = new FileTreeIterator(repository);
        }

        int fileCount;
        int shown;
        StringBuilder text = new StringBuilder();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             DiffFormatter formatter = new DiffFormatter(out)) {
            formatter.setRepository(repository);
            formatter.setDetectRenames(true);
            if (filter != null) {
                formatter.setPathFilter(filter);
            }
            List<DiffEntry> entries = formatter.scan(oldTree, newTree);
            fileCount = entries.size();
            shown = Math.min(fileCount, MAX_DIFF_ENTRIES);
            for (int i = 0; i < shown; i++) {
                out.reset();
                formatter.format(entries.get(i));
                formatter.flush();
                text.append(out.toString(StandardCharsets.UTF_8));
            }
        }

        TruncatedOutput output = truncateOutput(text.toString(), MAX_OUTPUT_CHARS);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("staged", staged);
        data.put("fileCount", fileCount);
        data.put("diff", output.text());
        data.put("truncated", output.truncated() || fileCount > shown);
        return data;
    }

    private Map<String, Object> log(Git git, Map<String, Object> args) throws Exception {
        int requested = McpResponseConverter.getIntParam(args, "maxCount", 10);
        int maxCount = Math.max(1, Math.min(requested, MAX_LOG_COUNT));
        List<String> paths = parsePaths(args.get("paths"));

        LogCommand command = git.log().setMaxCount(maxCount);
        for (String path : paths) {
            command.addPath(path);
        }

        List<Map<String, Object>> commits = new ArrayList<>();
        for (RevCommit commit : command.call()) {
            commits.add(commitSummary(commit));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("commits", commits);
        data.put("count", commits.size());
        return data;
    }

    private Map<String, Object> show(Git git, Map<String, Object> args) throws Exception {
        String ref = requireText(args, "ref", "show 必须指定 ref（例如 HEAD、main、HEAD~1 或提交 ID）");
        if (ref.length() > MAX_REF_LENGTH) {
            throw new IllegalArgumentException("ref 长度不能超过 " + MAX_REF_LENGTH + " 字符");
        }
        Repository repository = git.getRepository();
        ObjectId objectId = repository.resolve(ref);
        if (objectId == null) {
            throw new IllegalArgumentException("找不到引用: " + ref);
        }
        List<String> paths = parsePaths(args.get("paths"));
        TreeFilter filter = paths.isEmpty() ? null : PathFilterGroup.createFromStrings(paths);

        try (RevWalk walk = new RevWalk(repository)) {
            RevCommit commit = walk.parseCommit(objectId);
            AbstractTreeIterator oldTree = commit.getParentCount() > 0
                    ? treeParser(repository, walk.parseCommit(commit.getParent(0)))
                    : new EmptyTreeIterator();
            AbstractTreeIterator newTree = treeParser(repository, commit);

            int fileCount;
            StringBuilder text = new StringBuilder();
            try (ByteArrayOutputStream out = new ByteArrayOutputStream();
                 DiffFormatter formatter = new DiffFormatter(out)) {
                formatter.setRepository(repository);
                formatter.setDetectRenames(true);
                if (filter != null) {
                    formatter.setPathFilter(filter);
                }
                List<DiffEntry> entries = formatter.scan(oldTree, newTree);
                fileCount = entries.size();
                for (DiffEntry entry : entries) {
                    out.reset();
                    formatter.format(entry);
                    formatter.flush();
                    text.append(out.toString(StandardCharsets.UTF_8));
                }
            }

            TruncatedOutput output = truncateOutput(text.toString(), MAX_OUTPUT_CHARS);
            Map<String, Object> commitInfo = commitSummary(commit);
            commitInfo.put("message", commit.getFullMessage());
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("commit", commitInfo);
            data.put("fileCount", fileCount);
            data.put("diff", output.text());
            data.put("truncated", output.truncated());
            return data;
        }
    }

    private Map<String, Object> branches(Git git) throws Exception {
        List<String> local = new ArrayList<>();
        List<String> remote = new ArrayList<>();
        for (Ref ref : git.branchList().setListMode(ListBranchCommand.ListMode.ALL).call()) {
            String name = ref.getName();
            if (name.startsWith(Constants.R_HEADS)) {
                local.add(name.substring(Constants.R_HEADS.length()));
            } else if (name.startsWith(Constants.R_REMOTES)) {
                remote.add(name.substring(Constants.R_REMOTES.length()));
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("current", git.getRepository().getBranch());
        data.put("local", local);
        data.put("remote", remote);
        return data;
    }

    private Map<String, Object> add(Git git, Map<String, Object> args) throws Exception {
        List<String> paths = parsePaths(args.get("paths"));
        stagePaths(git, paths);

        Status status = git.status().call();
        Set<String> staged = new LinkedHashSet<>();
        staged.addAll(status.getAdded());
        staged.addAll(status.getChanged());
        staged.addAll(status.getRemoved());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("staged", new ArrayList<>(staged));
        return data;
    }

    private Map<String, Object> commit(Git git, Map<String, Object> args) throws Exception {
        String message = requireText(args, "message", "commit 必须指定 message");
        if (message.length() > MAX_COMMIT_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("commit message 长度不能超过 " + MAX_COMMIT_MESSAGE_LENGTH + " 字符");
        }
        List<String> paths = parsePaths(args.get("paths"));
        if (!paths.isEmpty()) {
            stagePaths(git, paths);
        }

        Status status = git.status().call();
        if (status.getAdded().isEmpty() && status.getChanged().isEmpty() && status.getRemoved().isEmpty()) {
            throw new IllegalArgumentException("没有可提交的变更：暂存区为空，请先修改文件并调用 add（或在 commit 时传 paths）");
        }
        if (!status.getConflicting().isEmpty()) {
            throw new IllegalArgumentException("存在未解决的冲突文件，无法提交: " + status.getConflicting());
        }

        PersonIdent identity = resolveIdentity(git, args);
        RevCommit commit = git.commit()
                .setMessage(message)
                .setAuthor(identity)
                .setCommitter(identity)
                .setAllowEmpty(false)
                .call();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("commitId", commit.getName());
        data.put("shortId", commit.abbreviate(SHORT_ID_LENGTH).name());
        data.put("branch", git.getRepository().getBranch());
        return data;
    }

    private Map<String, Object> checkout(Git git, Map<String, Object> args) throws Exception {
        String branch = validateBranchName(requireText(args, "branch", "checkout 必须指定 branch"));
        boolean create = McpResponseConverter.getBoolParam(args, "create", false);

        String previous = git.getRepository().getBranch();
        CheckoutCommand command = git.checkout().setName(branch);
        if (create) {
            command.setCreateBranch(true);
        }
        command.call();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("branch", git.getRepository().getBranch());
        data.put("previousBranch", previous);
        return data;
    }

    private Map<String, Object> initRepo(Path target) throws Exception {
        try (Git git = Git.init().setDirectory(target.toFile()).setInitialBranch("main").call()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("branch", git.getRepository().getBranch());
            return data;
        }
    }

    private Map<String, Object> cloneRepo(Path target, Map<String, Object> args) throws Exception {
        String url = requireText(args, "remoteUrl", "clone 必须指定 remoteUrl");
        validateRemoteUrl(url, allowLocalRemote);
        String branch = optionalBranch(args);

        CloneCommand command = Git.cloneRepository()
                .setURI(url)
                .setDirectory(target.toFile())
                .setCloneAllBranches(true)
                .setTimeout(REMOTE_TIMEOUT_SECONDS);
        if (branch != null) {
            command.setBranch(Constants.R_HEADS + branch);
        }
        applyCredential(command, args);

        try (Git git = command.call()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("branch", git.getRepository().getBranch());
            data.put("commitId", headCommitId(git.getRepository()));
            return data;
        }
    }

    private Map<String, Object> fetch(Git git, Map<String, Object> args) throws Exception {
        FetchCommand command = git.fetch()
                .setRemote(remoteName(args))
                .setTimeout(REMOTE_TIMEOUT_SECONDS);
        applyCredential(command, args);
        FetchResult result = command.call();

        List<Map<String, Object>> updates = new ArrayList<>();
        for (TrackingRefUpdate update : result.getTrackingRefUpdates()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("local", update.getLocalName());
            item.put("remote", update.getRemoteName());
            RefUpdate.Result status = update.getResult();
            item.put("status", status != null ? status.name() : "UNKNOWN");
            dataPutId(item, "oldId", update.getOldObjectId());
            dataPutId(item, "newId", update.getNewObjectId());
            updates.add(item);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("updates", updates);
        return data;
    }

    private Map<String, Object> pull(Git git, Map<String, Object> args) throws Exception {
        String branch = optionalBranch(args);
        PullCommand command = git.pull()
                .setRemote(remoteName(args))
                .setFastForward(MergeCommand.FastForwardMode.FF_ONLY)
                .setTimeout(REMOTE_TIMEOUT_SECONDS);
        if (branch != null) {
            command.setRemoteBranchName(branch);
        }
        applyCredential(command, args);
        PullResult result = command.call();

        MergeResult.MergeStatus mergeStatus = result.getMergeResult() == null
                ? null : result.getMergeResult().getMergeStatus();
        if (!result.isSuccessful()) {
            throw new IllegalArgumentException("pull 未完成（" + (mergeStatus != null ? mergeStatus.name() : "UNKNOWN")
                    + "）：仅允许 fast-forward，本地与远端可能已分叉，请人工处理");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("mergeStatus", mergeStatus != null ? mergeStatus.name() : "UNKNOWN");
        data.put("updated", mergeStatus == MergeResult.MergeStatus.FAST_FORWARD);
        data.put("commitId", headCommitId(git.getRepository()));
        return data;
    }

    private Map<String, Object> push(Git git, Map<String, Object> args) throws Exception {
        String branch = optionalBranch(args);
        if (branch == null) {
            branch = git.getRepository().getBranch();
        }
        if (branch == null || Constants.HEAD.equals(branch)) {
            throw new IllegalArgumentException("当前处于分离 HEAD 状态，请通过 branch 指定要推送的分支");
        }
        validateBranchName(branch);
        String refspec = Constants.R_HEADS + branch + ":" + Constants.R_HEADS + branch;

        PushCommand command = git.push()
                .setRemote(remoteName(args))
                .setTimeout(REMOTE_TIMEOUT_SECONDS)
                .add(refspec);
        applyCredential(command, args);

        List<Map<String, Object>> updates = new ArrayList<>();
        int rejected = 0;
        for (PushResult result : command.call()) {
            for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("remoteRef", update.getRemoteName());
                RemoteRefUpdate.Status status = update.getStatus();
                item.put("status", status != null ? status.name() : "UNKNOWN");
                if (update.getMessage() != null) {
                    item.put("message", truncateLine(update.getMessage(), 300));
                }
                if (status != RemoteRefUpdate.Status.OK && status != RemoteRefUpdate.Status.UP_TO_DATE) {
                    rejected++;
                }
                updates.add(item);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("branch", branch);
        data.put("results", updates);
        data.put("rejected", rejected);
        return data;
    }

    private void stagePaths(Git git, List<String> paths) throws Exception {
        if (paths.isEmpty()) {
            git.add().addFilepattern(".").call();
            git.add().setUpdate(true).addFilepattern(".").call();
            return;
        }
        for (String path : paths) {
            git.add().addFilepattern(path).call();
            git.add().setUpdate(true).addFilepattern(path).call();
        }
    }

    private PersonIdent resolveIdentity(Git git, Map<String, Object> args) {
        Repository repository = git.getRepository();
        String name = repository.getConfig().getString("user", null, "name");
        String email = repository.getConfig().getString("user", null, "email");

        String credentialId = optionalText(args, "credentialId");
        if (credentialId != null) {
            GitCredential credential = credentialsManager.getGitCredential(credentialId);
            if (credential != null) {
                if (!isBlank(credential.getAuthorName())) {
                    name = credential.getAuthorName();
                }
                if (!isBlank(credential.getAuthorEmail())) {
                    email = credential.getAuthorEmail();
                }
            }
        }
        if (isBlank(name)) {
            name = DEFAULT_AUTHOR_NAME;
        }
        if (isBlank(email)) {
            email = DEFAULT_AUTHOR_EMAIL;
        }
        return new PersonIdent(name.trim(), email.trim());
    }

    private void applyCredential(TransportCommand<?, ?> command, Map<String, Object> args) {
        String credentialId = optionalText(args, "credentialId");
        if (credentialId == null) {
            return;
        }
        GitCredential credential = credentialsManager.getGitCredential(credentialId);
        if (credential == null
                || (isBlank(credential.getUsername()) && isBlank(credential.getPassword()))) {
            throw new IllegalArgumentException("未找到 Git 凭据: " + credentialId
                    + "，请先用 list_credentials 查看可用的 Git 类型凭据");
        }
        command.setCredentialsProvider(new UsernamePasswordCredentialsProvider(
                credential.getUsername() == null ? "" : credential.getUsername(),
                credential.getPassword() == null ? "" : credential.getPassword()));
    }

    private static Map<String, Object> commitSummary(RevCommit commit) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("id", commit.getName());
        info.put("shortId", commit.abbreviate(SHORT_ID_LENGTH).name());
        PersonIdent author = commit.getAuthorIdent();
        info.put("author", author != null ? author.getName() : "");
        info.put("email", author != null ? author.getEmailAddress() : "");
        info.put("time", Instant.ofEpochSecond(commit.getCommitTime()).toString());
        info.put("subject", commit.getShortMessage());
        return info;
    }

    private static AbstractTreeIterator treeParser(Repository repository, RevCommit commit) throws IOException {
        try (ObjectReader reader = repository.newObjectReader()) {
            CanonicalTreeParser parser = new CanonicalTreeParser();
            parser.reset(reader, commit.getTree());
            return parser;
        }
    }

    private static AbstractTreeIterator headTreeParser(Repository repository) throws IOException {
        ObjectId head = repository.resolve(Constants.HEAD);
        if (head == null) {
            return new EmptyTreeIterator();
        }
        try (RevWalk walk = new RevWalk(repository)) {
            return treeParser(repository, walk.parseCommit(head));
        }
    }

    private static String headCommitId(Repository repository) {
        try {
            ObjectId id = repository.resolve(Constants.HEAD);
            return id != null ? id.name() : null;
        } catch (IOException e) {
            return null;
        }
    }

    private Path prepareWorkspaceRoot() {
        Path root = Paths.get(ruleProperties.getAttachmentPath(), "chat").toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalStateException("无法访问聊天目录: " + root, e);
        }
        return root;
    }

    private <T> T locked(Path path, GitAction<T> action) throws Exception {
        String key = path.toAbsolutePath().normalize().toString();
        ReentrantLock lock = REPO_LOCKS.computeIfAbsent(key, k -> new ReentrantLock());
        lock.lock();
        try {
            return action.run();
        } finally {
            try {
                WindowCache.reconfigure(new WindowCacheConfig());
            } finally {
                lock.unlock();
            }
        }
    }

    /**
     * 解析 repo 参数为工作区内的绝对路径，仅做词法校验，不要求存在
     */
    static Path resolveRepoPath(Path root, String repoRelative) {
        String repo = repoRelative == null || repoRelative.isBlank() ? "." : repoRelative.trim();
        if (CONTROL_CHARS.matcher(repo).find()) {
            throw new IllegalArgumentException("repo 包含非法控制字符");
        }
        String normalized = repo.replace('\\', '/');
        if (normalized.indexOf(':') >= 0) {
            throw new IllegalArgumentException("repo 必须是工作区内的相对路径，不能包含盘符或协议: " + truncateLine(repo, 100));
        }
        if (WINDOWS_ABSOLUTE.matcher(normalized).matches()
                || normalized.startsWith("/") || normalized.startsWith("\\")) {
            throw new IllegalArgumentException("repo 必须是工作区内的相对路径，不能是绝对路径: " + truncateLine(repo, 100));
        }
        for (String segment : normalized.split("/")) {
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("repo 不能包含 ..，仓库必须位于工作区根目录内: " + truncateLine(repo, 100));
            }
        }
        Path candidate = root.resolve(normalized).normalize();
        if (!candidate.startsWith(root)) {
            throw new IllegalArgumentException("仓库路径越界：execute_git 只能操作工作区根目录内的仓库");
        }
        return candidate;
    }

    static Path resolveExistingRepo(Path root, String repoRelative) throws IOException {
        Path candidate = resolveRepoPath(root, repoRelative);
        if (!Files.isDirectory(candidate)) {
            throw new IllegalArgumentException("仓库目录不存在: " + displayPath(root, candidate));
        }
        Path realRoot = root.toRealPath();
        Path real = candidate.toRealPath();
        if (!real.startsWith(realRoot)) {
            throw new IllegalArgumentException("仓库路径越界：execute_git 只能操作工作区根目录内的仓库");
        }
        if (Files.notExists(real.resolve(Constants.DOT_GIT))) {
            throw new IllegalArgumentException("目标目录不是 Git 仓库（缺少 .git）: " + displayPath(realRoot, real));
        }
        return real;
    }

    static Path resolveCreateTarget(Path root, String repoRelative) throws IOException {
        Path candidate = resolveRepoPath(root, repoRelative);
        Path realRoot = root.toRealPath();
        if (candidate.equals(root)) {
            throw new IllegalArgumentException("repo 不能是工作区根目录本身，请指定一个子目录");
        }
        if (Files.exists(candidate)) {
            Path real = candidate.toRealPath();
            if (!real.startsWith(realRoot)) {
                throw new IllegalArgumentException("仓库路径越界：execute_git 只能操作工作区根目录内的仓库");
            }
            if (!Files.isDirectory(real)) {
                throw new IllegalArgumentException("目标路径已存在且不是目录: " + displayPath(realRoot, real));
            }
            try (Stream<Path> children = Files.list(real)) {
                if (children.findAny().isPresent()) {
                    throw new IllegalArgumentException("目标目录已存在且不为空: " + displayPath(realRoot, real));
                }
            }
            return real;
        }
        Path existing = candidate.getParent();
        while (existing != null && Files.notExists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null || !existing.toRealPath().startsWith(realRoot)) {
            throw new IllegalArgumentException("仓库路径越界：execute_git 只能操作工作区根目录内的仓库");
        }
        return candidate;
    }

    static List<String> parsePaths(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof Collection<?> collection)) {
            throw new IllegalArgumentException("paths 必须是字符串数组");
        }
        if (collection.size() > MAX_PATHS) {
            throw new IllegalArgumentException("paths 最多包含 " + MAX_PATHS + " 项");
        }
        List<String> paths = new ArrayList<>(collection.size());
        for (Object item : collection) {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new IllegalArgumentException("paths 中的路径必须是非空字符串");
            }
            String path = text.trim().replace('\\', '/');
            while (path.startsWith("./")) {
                path = path.substring(2);
            }
            if (path.isEmpty()) {
                throw new IllegalArgumentException("paths 中的路径不能为空");
            }
            if (CONTROL_CHARS.matcher(path).find()) {
                throw new IllegalArgumentException("paths 中的路径包含非法控制字符");
            }
            if (WINDOWS_ABSOLUTE.matcher(path).matches() || path.startsWith("/")) {
                throw new IllegalArgumentException("paths 中的路径必须是仓库相对路径: " + truncateLine(path, 100));
            }
            for (String segment : path.split("/")) {
                if ("..".equals(segment)) {
                    throw new IllegalArgumentException("paths 中的路径不能包含 ..: " + truncateLine(path, 100));
                }
                if (Constants.DOT_GIT.equals(segment)) {
                    throw new IllegalArgumentException("paths 中的路径不能指向 .git 内部: " + truncateLine(path, 100));
                }
            }
            paths.add(path);
        }
        return paths;
    }

    static void validateRemoteUrl(String rawUrl, boolean allowLocalRemote) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("remoteUrl 不能为空");
        }
        String url = rawUrl.trim();
        if (CONTROL_CHARS.matcher(url).find() || url.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("remoteUrl 不能包含空白或控制字符");
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("file:")) {
            if (!allowLocalRemote) {
                throw new IllegalArgumentException("出于安全考虑，禁止使用 file:// 本地仓库作为远端");
            }
        } else if (lower.startsWith("ftp:") || lower.startsWith("ftps:")
                || lower.startsWith("sftp:") || lower.startsWith("git:")) {
            throw new IllegalArgumentException("不支持的远端协议，仅支持 http/https/ssh");
        }
        if (WINDOWS_ABSOLUTE.matcher(url).matches() || url.startsWith("/") || url.startsWith("\\")
                || url.startsWith("./") || url.startsWith("../") || ".".equals(url) || "..".equals(url)) {
            throw new IllegalArgumentException("remoteUrl 必须是远端地址，不能是本地路径");
        }

        if (url.contains("://")) {
            URIish uri = parseUri(url);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!Set.of("http", "https", "ssh", "file").contains(scheme)) {
                throw new IllegalArgumentException("不支持的远端协议: " + scheme + "，仅支持 http/https/ssh");
            }
            if ("file".equals(scheme) && !allowLocalRemote) {
                throw new IllegalArgumentException("出于安全考虑，禁止使用 file:// 本地仓库作为远端");
            }
            if (uri.getPass() != null) {
                throw new IllegalArgumentException("remoteUrl 不能内嵌密码，请改用 credentialId");
            }
            if (("http".equals(scheme) || "https".equals(scheme))
                    && (uri.getHost() == null || uri.getHost().isBlank())) {
                throw new IllegalArgumentException("remoteUrl 缺少主机名");
            }
            if (!"file".equals(scheme)) {
                validateEgress(url);
            }
            return;
        }

        var matcher = SCP_LIKE.matcher(url);
        if (matcher.matches()) {
            validateEgressHost(matcher.group(2));
            parseUri(url);
            return;
        }
        throw new IllegalArgumentException("remoteUrl 仅支持 http://、https://、ssh:// 或 git@host:path 形式");
    }

    private static void validateEgress(String url) {
        try {
            SsrfValidator.validateRemote(url);
        } catch (SecurityException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    private static void validateEgressHost(String host) {
        try {
            SsrfValidator.validateHost(host);
        } catch (SecurityException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    private static URIish parseUri(String url) {
        try {
            return new URIish(url);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("remoteUrl 格式无效: " + truncateLine(url, 200));
        }
    }

    static TruncatedOutput truncateOutput(String text, int maxChars) {
        if (text == null) {
            return new TruncatedOutput("", false, 0);
        }
        if (maxChars <= 0 || text.length() <= maxChars) {
            return new TruncatedOutput(text, false, text.length());
        }
        String suffix = "\n... (已截断，原文 " + text.length() + " 字符)";
        return new TruncatedOutput(text.substring(0, maxChars) + suffix, true, text.length());
    }

    private static String relative(Path root, Path target) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path normalizedTarget = target.toAbsolutePath().normalize();
        if (normalizedTarget.equals(normalizedRoot)) {
            return ".";
        }
        try {
            return normalizedRoot.relativize(normalizedTarget).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return normalizedTarget.getFileName().toString();
        }
    }

    private static String displayPath(Path root, Path target) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path normalizedTarget = target.toAbsolutePath().normalize();
        return normalizedTarget.startsWith(normalizedRoot) ? relative(normalizedRoot, normalizedTarget) : ".";
    }

    private static String remoteName(Map<String, Object> args) {
        String remote = optionalText(args, "remote");
        if (remote == null) {
            return "origin";
        }
        if (remote.length() > MAX_REMOTE_NAME_LENGTH
                || remote.startsWith("-") || remote.contains("..")
                || remote.contains("/") || remote.contains("\\") || remote.contains(":")) {
            throw new IllegalArgumentException("remote 名称无效: " + truncateLine(remote, 100));
        }
        return remote;
    }

    private static String optionalBranch(Map<String, Object> args) {
        String branch = optionalText(args, "branch");
        return branch == null ? null : validateBranchName(branch);
    }

    private static String validateBranchName(String branch) {
        if (branch.length() > MAX_REF_LENGTH) {
            throw new IllegalArgumentException("branch 长度不能超过 " + MAX_REF_LENGTH + " 字符");
        }
        if (branch.startsWith("refs/")) {
            throw new IllegalArgumentException("branch 请使用短名称，例如 main，而不是 " + truncateLine(branch, 100));
        }
        if (!Repository.isValidRefName(Constants.R_HEADS + branch)) {
            throw new IllegalArgumentException("分支名无效: " + truncateLine(branch, 100));
        }
        return branch;
    }

    private static String requireText(Map<String, Object> args, String key, String message) {
        String value = optionalText(args, key);
        if (value == null) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }

    private static String optionalText(Map<String, Object> args, String key) {
        String value = McpResponseConverter.getStringParam(args, key);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void dataPutId(Map<String, Object> target, String key, ObjectId id) {
        if (id != null) {
            target.put(key, id.name());
        }
    }

    private static String truncateLine(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= maxLength ? singleLine
                : singleLine.substring(0, maxLength) + "...";
    }

    private static String describeGitError(Throwable error) {
        Throwable cause = error;
        Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        while (cause != null && seen.add(cause)) {
            if (cause instanceof NoHeadException) {
                return "仓库还没有任何提交，无法执行该操作";
            }
            if (cause instanceof RepositoryNotFoundException) {
                return "目标目录不是有效的 Git 仓库";
            }
            if (cause instanceof LockFailedException) {
                return "Git 索引被占用（可能存在 index.lock），请稍后重试";
            }
            if (cause instanceof CheckoutConflictException) {
                return "检出失败：本地修改与目标分支冲突，请先提交或还原改动";
            }
            if (cause instanceof RefAlreadyExistsException) {
                return "分支已存在，如需切换请将 create 设为 false";
            }
            if (cause instanceof RefNotFoundException) {
                return "分支或引用不存在，请先用 branches 查看可用分支";
            }
            if (cause instanceof InvalidRemoteException || cause instanceof NoRemoteRepositoryException) {
                return "远端仓库未配置或地址不可用，请检查 remote 与 remoteUrl";
            }
            if (cause instanceof TransportException) {
                String message = cause.getMessage() == null ? ""
                        : cause.getMessage().toLowerCase(Locale.ROOT);
                if (message.contains("not authorized") || message.contains("authentication")
                        || message.contains("401") || message.contains("403")
                        || message.contains("invalid credentials")) {
                    return "远端认证失败，请检查 credentialId 对应的用户名/密码或 Token";
                }
                return "远端通信失败: " + truncateLine(cause.getMessage(), 300);
            }
            if (cause instanceof WrongRepositoryStateException) {
                return "仓库状态不允许该操作: " + truncateLine(cause.getMessage(), 300);
            }
            cause = cause.getCause();
        }
        String message = error.getMessage();
        if (message != null && !message.isBlank()) {
            return truncateLine(message, 500);
        }
        return "Git 操作失败: " + error.getClass().getSimpleName();
    }

    record TruncatedOutput(String text, boolean truncated, int originalLength) {
    }
}
