package org.holic.javspy.javbusapi.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 115 开放平台「磁力云下载（离线下载）」客户端。
 *
 * <p>授权走官方「设备码 + PKCE」流程：先用 AppID 申请设备码并展示二维码，用户用 115 App 扫码确认后
 * 换取 access_token / refresh_token。AppSecret 不参与该流程，也不需要保存。refresh_token 每次刷新都会轮换，
 * 因此凭证统一由 {@link Pan115TokenStore} 持久化（数据库单行表），刷新与保存都在同一把锁内完成。</p>
 */
@Component
public class Pan115Client {

    private static final String PASSPORT_BASE = "https://passportapi.115.com";
    private static final String QRCODE_BASE = "https://qrcodeapi.115.com";
    private static final String OPEN_API_BASE = "https://proapi.115.com";
    private static final String MAGNET_PREFIX = "magnet:?";
    private static final String DEFAULT_SAVE_DIR_ID = "0";
    private static final long ACCESS_EXPIRY_MARGIN_MS = 5 * 60 * 1000L;
    private static final long AUTH_SESSION_TTL_MS = 15 * 60 * 1000L;
    private static final int MAX_TASK_PAGES = 50;
    private static final SecureRandom RANDOM = new SecureRandom();
    /** 刷新凭证已失效/被吊销：必须停止重试并重新扫码授权。 */
    private static final Set<Integer> TERMINAL_AUTH_CODES = Set.of(40140116, 40140119, 40140120, 40140137);
    /** access_token 失效：读取最新凭证（或刷新）后可以重试一次。 */
    private static final Set<Integer> ACCESS_INVALID_CODES = Set.of(40140125, 40140126);
    private static final Map<Integer, String> TASK_ERROR_MESSAGES = Map.of(
            91006, "115 存储空间不足",
            980004, "115 云下载操作失败",
            990002, "115 请求参数错误",
            1000011, "单次最多添加 115 个链接",
            1000012, "115 云下载配额已用完");

    public enum AddResult {
        ADDED,
        ALREADY_EXISTS
    }

    private String clientId;
    private String saveDirId;
    private boolean settingsLoaded;
    private final ObjectMapper objectMapper;
    private final Pan115TokenStore tokenStore;
    private final OkHttpClient httpClient;
    private final Map<String, AuthSession> pendingAuth = new ConcurrentHashMap<>();
    private final Object tokenLock = new Object();

    @Autowired
    public Pan115Client(@Value("${javspy.pan115.client-id:}") String clientId,
                        @Value("${javspy.pan115.save-dir-id:0}") String saveDirId,
                        ObjectMapper objectMapper, Pan115TokenStore tokenStore) {
        this(clientId, saveDirId, objectMapper, tokenStore, new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build());
    }

    Pan115Client(String clientId, String saveDirId, ObjectMapper objectMapper, Pan115TokenStore tokenStore,
                 OkHttpClient httpClient) {
        this.clientId = StringUtils.trimToEmpty(clientId);
        String dir = StringUtils.trimToEmpty(saveDirId);
        this.saveDirId = StringUtils.isBlank(dir) ? DEFAULT_SAVE_DIR_ID : dir;
        this.objectMapper = objectMapper;
        this.tokenStore = tokenStore;
        this.httpClient = httpClient;
    }

    private synchronized void loadSettings() {
        if (settingsLoaded) return;
        List<String> settings = tokenStore.loadSettings();
        if (!settings.isEmpty()) {
            clientId = settings.get(0);
            saveDirId = settings.get(1);
        }
        settingsLoaded = true;
    }

    public synchronized Map<String, Object> settings() {
        loadSettings();
        return Map.of("clientId", clientId, "saveDirId", saveDirId, "authorized", isAuthorized());
    }

    public synchronized Map<String, Object> saveSettings(String appId, String directory) {
        if (appId == null || directory == null) throw new IllegalArgumentException("缺少 AppID 或保存目录 ID");
        String id = appId.trim();
        String dir = StringUtils.defaultIfBlank(directory.trim(), DEFAULT_SAVE_DIR_ID);
        if (!id.matches("[A-Za-z0-9_-]{0,128}")) throw new IllegalArgumentException("AppID 格式不正确");
        if (!dir.matches("[0-9]{1,32}")) throw new IllegalArgumentException("保存目录 ID 必须为 1 至 32 位数字");
        loadSettings();
        boolean changed = !clientId.equals(id);
        tokenStore.saveSettings(id, dir, changed);
        if (changed) pendingAuth.clear();
        clientId = id;
        saveDirId = dir;
        return settings();
    }

    public synchronized boolean isConfigured() {
        loadSettings();
        return StringUtils.isNotBlank(clientId);
    }

    public synchronized boolean isAuthorized() {
        if (!isConfigured()) {
            return false;
        }
        Pan115TokenStore.Token token = tokenStore.load();
        return token != null
                && clientId.equals(token.getClientId())
                && StringUtils.isNoneBlank(token.getAccessToken(), token.getRefreshToken());
    }

    public synchronized Status status() {
        boolean configured = isConfigured();
        return new Status(configured, configured && isAuthorized());
    }

    // ------------------------------------------------------------------ 扫码授权

    public synchronized AuthStart startAuth() {
        requireConfigured();
        String verifier = generateCodeVerifier();
        FormBody form = new FormBody.Builder()
                .add("client_id", clientId)
                .add("code_challenge", codeChallenge(verifier))
                .add("code_challenge_method", "sha256")
                .build();
        Request request = new Request.Builder().url(PASSPORT_BASE + "/open/authDeviceCode").post(form).build();
        JsonReply reply = call(request, "115 授权请求失败");
        JsonNode root = reply.json;
        JsonNode data = root == null ? null : root.path("data");
        if (root == null || !isStateSuccess(root) || data == null || StringUtils.isBlank(data.path("qrcode").asText())) {
            String detail = root == null ? "（HTTP " + reply.httpCode + "）"
                    : "：" + failureMessage(root, "请检查 Client ID 是否正确");
            throw new IllegalStateException("获取 115 授权二维码失败" + detail);
        }
        long now = System.currentTimeMillis();
        pendingAuth.values().removeIf(session -> now - session.createdAt > AUTH_SESSION_TTL_MS);
        String sessionId = UUID.randomUUID().toString().replace("-", "");
        pendingAuth.put(sessionId, new AuthSession(sessionId, verifier, data.path("uid").asText(),
                data.path("time").asText(), data.path("sign").asText(), now));
        return new AuthStart(sessionId, data.path("qrcode").asText());
    }

    public synchronized AuthPoll pollAuth(String sessionId) {
        requireConfigured();
        AuthSession session = sessionId == null ? null : pendingAuth.get(sessionId);
        if (session == null || System.currentTimeMillis() - session.createdAt > AUTH_SESSION_TTL_MS) {
            if (session != null) {
                pendingAuth.remove(sessionId);
            }
            return new AuthPoll("invalid", "二维码已失效，请刷新二维码后重新扫码");
        }
        HttpUrl url = HttpUrl.parse(QRCODE_BASE + "/get/status/").newBuilder()
                .addQueryParameter("uid", session.uid)
                .addQueryParameter("time", session.time)
                .addQueryParameter("sign", session.sign)
                .build();
        JsonReply reply = call(new Request.Builder().url(url).get().build(), "115 授权状态查询失败");
        JsonNode root = reply.json;
        int state = root == null ? -1 : root.path("state").asInt(-1);
        if (state == 0) {
            pendingAuth.remove(sessionId);
            return new AuthPoll("invalid", "二维码已失效，请刷新二维码后重新扫码");
        }
        if (root == null || state != 1) {
            String detail = root == null ? "（HTTP " + reply.httpCode + "）" : "：" + failureMessage(root, "请稍后重试");
            throw new IllegalStateException("115 授权状态查询失败" + detail);
        }
        JsonNode data = root.path("data");
        int status = data.path("status").asInt(0);
        String serverMessage = data.path("msg").asText("");
        if (status == 2) {
            return exchangeCode(session);
        }
        if (status == 1) {
            return new AuthPoll("scanned", StringUtils.isBlank(serverMessage)
                    ? "已扫码，请在 115 App 中确认授权" : serverMessage);
        }
        return new AuthPoll("pending", serverMessage);
    }

    private AuthPoll exchangeCode(AuthSession session) {
        FormBody form = new FormBody.Builder()
                .add("uid", session.uid)
                .add("code_verifier", session.verifier)
                .build();
        Request request = new Request.Builder().url(PASSPORT_BASE + "/open/deviceCodeToToken").post(form).build();
        JsonReply reply = call(request, "115 授权失败");
        JsonNode root = reply.json;
        JsonNode data = root == null ? null : root.path("data");
        if (root == null || !isStateSuccess(root) || data == null || StringUtils.isBlank(data.path("access_token").asText())) {
            String detail = root == null ? "（HTTP " + reply.httpCode + "）" : "：" + failureMessage(root, "请重新扫码授权");
            pendingAuth.remove(session.sessionId);
            throw new IllegalStateException("115 授权失败" + detail);
        }
        synchronized (tokenLock) {
            saveTokenData(data, null);
        }
        pendingAuth.remove(session.sessionId);
        return new AuthPoll("authorized", "115 授权成功");
    }

    private void saveTokenData(JsonNode data, String previousRefreshToken) {
        String accessToken = data.path("access_token").asText("");
        String refreshToken = data.path("refresh_token").asText("");
        if (StringUtils.isBlank(refreshToken)) {
            refreshToken = StringUtils.trimToEmpty(previousRefreshToken);
        }
        if (StringUtils.isBlank(accessToken) || StringUtils.isBlank(refreshToken)) {
            throw new IllegalStateException("115 返回的授权凭证不完整，请重新扫码授权");
        }
        long expiresIn = data.path("expires_in").asLong(7200L);
        long expiresAt = System.currentTimeMillis() + Math.max(0L, expiresIn) * 1000L;
        tokenStore.save(new Pan115TokenStore.Token(clientId, accessToken, refreshToken, expiresAt));
    }

    // ------------------------------------------------------------------ 云下载任务

    public synchronized AddResult addMagnet(String code, String magnet) {
        String filmCode = FilmCodes.normalizeCode(code);
        if (filmCode == null) {
            throw new IllegalArgumentException("请提供有效的影片番号");
        }
        Pattern titleCode = FilmCodes.titleCodePattern(filmCode);
        String link = StringUtils.trimToEmpty(magnet);
        if (!StringUtils.startsWithIgnoreCase(link, MAGNET_PREFIX)
                || link.length() == MAGNET_PREFIX.length()
                || link.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请提供一条有效的磁力链接");
        }
        requireConfigured();

        String hash = magnetHash(link);
        if (taskExists(titleCode, hash)) {
            return AddResult.ALREADY_EXISTS;
        }
        JsonNode root = addTaskUrls(link);
        JsonNode data = root.path("data");
        JsonNode item = data.isObject() ? data : (data.isArray() && data.size() > 0 ? data.get(0) : null);
        if (item != null && item.isObject() && !isStateSuccess(item)) {
            throw new IllegalStateException(taskFailureMessage(item, "115 拒绝添加该磁链，请检查链接是否有效"));
        }
        if (!isStateSuccess(root)) {
            throw new IllegalStateException(taskFailureMessage(item != null && item.isObject() ? item : root,
                    "115 拒绝添加该磁链，请检查链接是否有效"));
        }
        return AddResult.ADDED;
    }

    public synchronized List<String> downloadingCodes(List<String> codes) {
        if (!isConfigured() || codes == null || codes.isEmpty() || !isAuthorized()) {
            return List.of();
        }
        List<TaskInfo> downloading = listTasks().stream()
                .filter(TaskInfo::isDownloading)
                .collect(Collectors.toList());
        return codes.stream().distinct().filter(code -> {
            String filmCode = FilmCodes.normalizeCode(code);
            if (filmCode == null) {
                return false;
            }
            Pattern titleCode = FilmCodes.titleCodePattern(filmCode);
            return downloading.stream().anyMatch(task -> task.matches(titleCode, null));
        }).collect(Collectors.toList());
    }

    private boolean taskExists(Pattern titleCode, String hash) {
        return listTasks().stream().anyMatch(task -> task.matches(titleCode, hash));
    }

    private List<TaskInfo> listTasks() {
        List<TaskInfo> tasks = new ArrayList<>();
        int page = 1;
        int pageCount = 1;
        do {
            final int currentPage = page;
            HttpUrl url = HttpUrl.parse(OPEN_API_BASE + "/open/offline/get_task_list").newBuilder()
                    .addQueryParameter("page", String.valueOf(currentPage))
                    .build();
            JsonNode root = executeAuthed(token -> new Request.Builder().url(url)
                    .header("Authorization", "Bearer " + token).get().build(), "无法读取 115 云下载任务列表");
            if (!isStateSuccess(root)) {
                throw new IllegalStateException("无法读取 115 云下载任务列表：" + failureMessage(root, "请稍后重试"));
            }
            JsonNode data = root.path("data");
            JsonNode array = data.path("tasks");
            if (array.isArray()) {
                array.forEach(task -> tasks.add(new TaskInfo(task)));
            }
            pageCount = data.path("page_count").asInt(1);
            page++;
        } while (page <= pageCount && page <= MAX_TASK_PAGES);
        return tasks;
    }

    private JsonNode addTaskUrls(String magnet) {
        RequestBody body = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("urls", magnet)
                .addFormDataPart("wp_path_id", saveDirId)
                .build();
        HttpUrl url = HttpUrl.parse(OPEN_API_BASE + "/open/offline/add_task_urls");
        return executeAuthed(token -> new Request.Builder().url(url)
                .header("Authorization", "Bearer " + token).post(body).build(), "115 云下载提交失败");
    }

    // ------------------------------------------------------------------ 凭证刷新与带鉴权请求

    private String tokenForRequest(String failedAccessToken) {
        synchronized (tokenLock) {
            Pan115TokenStore.Token token = tokenStore.load();
            if (token == null || !clientId.equals(token.getClientId())
                    || StringUtils.isBlank(token.getAccessToken())
                    || StringUtils.isBlank(token.getRefreshToken())) {
                throw new Pan115UnauthorizedException("尚未授权 115，请先在磁力弹窗中扫码授权");
            }
            long now = System.currentTimeMillis();
            boolean usable = StringUtils.isNotBlank(token.getAccessToken())
                    && token.getExpiresAt() > now + ACCESS_EXPIRY_MARGIN_MS;
            // 被拒绝的正是当前这份 access_token 时只能刷新；否则（别处已刷新/仍是有效凭证）直接用存盘的凭证。
            if (usable && (failedAccessToken == null || !failedAccessToken.equals(token.getAccessToken()))) {
                return token.getAccessToken();
            }
            return refreshAccessToken(token);
        }
    }

    private String refreshAccessToken(Pan115TokenStore.Token token) {
        FormBody form = new FormBody.Builder().add("refresh_token", token.getRefreshToken()).build();
        Request request = new Request.Builder().url(PASSPORT_BASE + "/open/refreshToken").post(form).build();
        JsonReply reply = call(request, "115 授权刷新失败");
        JsonNode root = reply.json;
        JsonNode data = root == null ? null : root.path("data");
        int code = codeOf(root);
        boolean success = root != null && isStateSuccess(root)
                && data != null && StringUtils.isNotBlank(data.path("access_token").asText());
        if (!success) {
            boolean terminal = TERMINAL_AUTH_CODES.contains(code) || ACCESS_INVALID_CODES.contains(code);
            if (terminal) {
                tokenStore.clear();
                throw new Pan115UnauthorizedException("115 授权已失效，请重新扫码授权"
                        + (code != 0 ? "（错误码 " + code + "）" : ""));
            }
            String detail = root == null ? "（HTTP " + reply.httpCode + "）" : "：" + failureMessage(root, "请稍后重试");
            throw new IllegalStateException("115 授权刷新失败" + detail);
        }
        saveTokenData(data, token.getRefreshToken());
        return data.path("access_token").asText();
    }

    private JsonNode executeAuthed(Function<String, Request> requestFactory, String errorPrefix) {
        String token = tokenForRequest(null);
        for (int attempt = 0; attempt < 2; attempt++) {
            JsonReply reply = call(requestFactory.apply(token), errorPrefix);
            int code = codeOf(reply.json);
            if (TERMINAL_AUTH_CODES.contains(code)) {
                tokenStore.clear();
                throw new Pan115UnauthorizedException("115 授权已失效，请重新扫码授权（错误码 " + code + "）");
            }
            boolean accessRejected = ACCESS_INVALID_CODES.contains(code) || (reply.httpCode == 401 && code == 0);
            if (accessRejected) {
                if (attempt == 0) {
                    // 先读最新存盘凭证，没有再刷新；刷新是单飞且受锁保护的
                    token = tokenForRequest(token);
                    continue;
                }
                tokenStore.clear();
                throw new Pan115UnauthorizedException("115 授权已失效，请重新扫码授权");
            }
            if (reply.json == null) {
                String detail = reply.httpCode >= 400 ? "（HTTP " + reply.httpCode + "）" : "（返回内容无法解析）";
                throw new IllegalStateException(errorPrefix + detail);
            }
            return reply.json;
        }
        throw new Pan115UnauthorizedException("115 授权已失效，请重新扫码授权");
    }

    // ------------------------------------------------------------------ HTTP 与解析辅助

    private JsonReply call(Request request, String errorPrefix) {
        try (Response response = httpClient.newCall(request).execute()) {
            ResponseBody body = response.body();
            String text = body == null ? "" : body.string();
            JsonNode json = null;
            if (StringUtils.isNotBlank(text)) {
                try {
                    json = objectMapper.readTree(text);
                } catch (JsonProcessingException ignored) {
                    // 非 JSON 响应（网关错误页等）按 HTTP 状态报错
                }
            }
            return new JsonReply(response.code(), json);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(errorPrefix + "：115 通信失败，请检查服务器能否访问 115 开放平台", e);
        }
    }

    private void requireConfigured() {
        if (!isConfigured()) {
            throw new IllegalStateException("请先在「115 配置」中填写 AppID，或设置 JAVSPY_PAN115_CLIENT_ID");
        }
    }

    private static String generateCodeVerifier() {
        byte[] bytes = new byte[64];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String codeChallenge(String verifier) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(digest.digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", e);
        }
    }

    /** 兼容 state 为 true / 1 / "1" 三种写法；缺失 state 时退回用 code == 0 判断。 */
    private static boolean isStateSuccess(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return false;
        }
        JsonNode state = node.path("state");
        if (state.isBoolean()) {
            return state.asBoolean();
        }
        if (state.isNumber()) {
            return state.asInt() == 1;
        }
        if (state.isTextual()) {
            String value = state.asText();
            return "true".equalsIgnoreCase(value) || "1".equals(value);
        }
        return codeOf(node) == 0;
    }

    private static int codeOf(JsonNode node) {
        return node == null ? 0 : node.path("code").asInt(0);
    }

    private static String failureMessage(JsonNode root, String fallback) {
        if (root == null) {
            return fallback;
        }
        String message = root.path("message").asText("");
        if (StringUtils.isBlank(message)) {
            message = root.path("msg").asText("");
        }
        if (StringUtils.isBlank(message)) {
            message = fallback;
        }
        int code = codeOf(root);
        return code != 0 ? message + "（错误码 " + code + "）" : message;
    }

    private static String taskFailureMessage(JsonNode node, String fallback) {
        int code = codeOf(node);
        String mapped = TASK_ERROR_MESSAGES.get(code);
        if (StringUtils.isBlank(mapped)) {
            mapped = node.path("message").asText("");
        }
        if (StringUtils.isBlank(mapped)) {
            mapped = fallback;
        }
        return code != 0 ? mapped + "（错误码 " + code + "）" : mapped;
    }

    private static String magnetHash(String magnet) {
        int queryStart = magnet.indexOf('?');
        if (queryStart < 0) {
            return null;
        }
        for (String param : magnet.substring(queryStart + 1).split("&")) {
            if (!param.toLowerCase(Locale.ROOT).startsWith("xt=urn:btih:")) {
                continue;
            }
            String hash = param.substring("xt=urn:btih:".length());
            if (hash.matches("[0-9a-fA-F]{40}")) {
                return hash.toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static final class TaskInfo {
        private final String name;
        private final int status;
        private final String infoHash;

        private TaskInfo(JsonNode task) {
            this.name = FilmCodes.normalizeText(task.path("name").asText());
            this.status = task.path("status").asInt(-2);
            this.infoHash = task.path("info_hash").asText("").trim().toLowerCase(Locale.ROOT);
        }

        /** 115 状态：0 分配中、1 下载中、2 下载成功、-1 下载失败。 */
        private boolean isDownloading() {
            return status == 0 || status == 1;
        }

        private boolean matches(Pattern titleCode, String hash) {
            if (titleCode.matcher(name).find()) {
                return true;
            }
            return StringUtils.isNotBlank(hash) && hash.equals(infoHash);
        }
    }

    private static final class AuthSession {
        private final String sessionId;
        private final String verifier;
        private final String uid;
        private final String time;
        private final String sign;
        private final long createdAt;

        private AuthSession(String sessionId, String verifier, String uid, String time, String sign, long createdAt) {
            this.sessionId = sessionId;
            this.verifier = verifier;
            this.uid = uid;
            this.time = time;
            this.sign = sign;
            this.createdAt = createdAt;
        }
    }

    private static final class JsonReply {
        private final int httpCode;
        private final JsonNode json;

        private JsonReply(int httpCode, JsonNode json) {
            this.httpCode = httpCode;
            this.json = json;
        }
    }

    /** 115 授权缺失/失效，需要用户重新扫码。属于业务错误（IllegalStateException），由控制器转为失败结果。 */
    public static class Pan115UnauthorizedException extends IllegalStateException {
        public Pan115UnauthorizedException(String message) {
            super(message);
        }
    }

    public static final class Status {
        private final boolean configured;
        private final boolean authorized;

        public Status(boolean configured, boolean authorized) {
            this.configured = configured;
            this.authorized = authorized;
        }

        public boolean isConfigured() {
            return configured;
        }

        public boolean isAuthorized() {
            return authorized;
        }
    }

    public static final class AuthStart {
        private final String sessionId;
        private final String qrcode;

        public AuthStart(String sessionId, String qrcode) {
            this.sessionId = sessionId;
            this.qrcode = qrcode;
        }

        public String getSessionId() {
            return sessionId;
        }

        public String getQrcode() {
            return qrcode;
        }
    }

    public static final class AuthPoll {
        private final String state;
        private final String message;

        public AuthPoll(String state, String message) {
            this.state = state;
            this.message = message;
        }

        public String getState() {
            return state;
        }

        public String getMessage() {
            return message;
        }
    }
}
