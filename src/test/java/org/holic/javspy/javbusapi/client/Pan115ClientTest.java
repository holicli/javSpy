package org.holic.javspy.javbusapi.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.holic.javspy.javbusapi.client.Pan115Client.AddResult;
import org.holic.javspy.javbusapi.controller.MagnetDownloadController;
import org.holic.javspy.javbusapi.controller.Pan115Controller;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.holic.javspy.javbusapi.client.Pan115Client.AddResult.ADDED;
import static org.holic.javspy.javbusapi.client.Pan115Client.AddResult.ALREADY_EXISTS;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class Pan115ClientTest {

    private static final String CLIENT_ID = "client-123";
    private static final String CODE = "TEST-001";
    private static final String HASH = "0123456789abcdef0123456789abcdef01234567";
    private static final String MAGNET = "magnet:?xt=urn:btih:" + HASH + "&dn=Example";
    private static final String TASK_EMPTY = "{\"state\":true,\"message\":\"\",\"code\":0,"
            + "\"data\":{\"page\":1,\"page_count\":1,\"count\":0,\"tasks\":[]}}";
    private static final String ADD_OK = "{\"state\":true,\"message\":\"\",\"code\":0,\"data\":[{\"state\":true,"
            + "\"code\":0,\"message\":\"\",\"info_hash\":\"" + HASH + "\",\"url\":\"" + MAGNET + "\"}]}";

    private final List<Request> requests = new ArrayList<>();
    private final Deque<Response.Builder> responses = new ArrayDeque<>();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MemoryTokenStore store = new MemoryTokenStore();
    private final Pan115Client client = new Pan115Client(CLIENT_ID, "0", objectMapper, store,
            new OkHttpClient.Builder().addInterceptor(chain -> {
                requests.add(chain.request());
                return responses.removeFirst().request(chain.request()).build();
            }).build());

    @Test
    void savesDirectoryAcrossRestartsAndResetsAuthOnlyForNewApp() {
        seedValidToken();
        assertEquals(true, client.saveSettings(CLIENT_ID, "9007199254740993").get("authorized"));
        Pan115Client restarted = new Pan115Client("", "0", objectMapper, store);
        assertEquals("9007199254740993", restarted.settings().get("saveDirId"));
        assertTrue(restarted.isAuthorized());
        assertEquals(false, restarted.saveSettings("other", "").get("authorized"));
        assertNull(store.load());
        restarted.saveSettings("", "0");
        assertFalse(new Pan115Client(CLIENT_ID, "0", objectMapper, store).isConfigured());
    }

    @Test
    void configApiValidatesAndDoesNotExposeTokens() throws Exception {
        seedValidToken();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Pan115Controller(client)).build();
        mvc.perform(post("/javbus-api/pan115/config").contentType("application/json")
                .content("{\"clientId\":\"other\",\"saveDirId\":\"-1\"}"))
                .andExpect(jsonPath("$.success").value(false));
        mvc.perform(get("/javbus-api/pan115/config"))
                .andExpect(jsonPath("$.data.clientId").value(CLIENT_ID))
                .andExpect(jsonPath("$.data.authorized").value(true))
                .andExpect(jsonPath("$.data.accessToken").doesNotExist())
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist());
    }

    // ------------------------------------------------------------------ 扫码授权

    @Test
    void completesDeviceCodePkceFlowAndStoresTokens() throws Exception {
        String qrcode = "https://qrcode.115.com/abc";
        reply(200, "{\"state\":1,\"code\":0,\"message\":\"\",\"data\":{\"uid\":\"uid-1\",\"time\":1700000000,"
                + "\"qrcode\":\"" + qrcode + "\",\"sign\":\"sign-1\"}}");
        reply(200, "{\"state\":1,\"data\":{\"status\":1,\"msg\":\"已扫码，请确认\"}}");
        reply(200, "{\"state\":1,\"data\":{\"status\":2,\"msg\":\"确认登录\"}}");
        reply(200, "{\"state\":1,\"code\":0,\"message\":\"\",\"data\":{\"access_token\":\"access-1\","
                + "\"refresh_token\":\"refresh-1\",\"expires_in\":7200}}");

        Pan115Client.AuthStart start = client.startAuth();
        assertEquals(qrcode, start.getQrcode());
        assertFalse(start.getSessionId().isEmpty());

        Request startRequest = requests.get(0);
        assertEquals("POST", startRequest.method());
        assertEquals("passportapi.115.com", startRequest.url().host());
        assertEquals("/open/authDeviceCode", startRequest.url().encodedPath());
        FormBody startForm = (FormBody) startRequest.body();
        assertEquals(CLIENT_ID, formValue(startForm, "client_id"));
        assertEquals("sha256", formValue(startForm, "code_challenge_method"));
        String challenge = formValue(startForm, "code_challenge");
        assertNotNull(challenge);
        assertTrue(challenge.matches("[A-Za-z0-9_-]{43}"));
        assertNull(formValue(startForm, "client_secret"));

        Pan115Client.AuthPoll scanned = client.pollAuth(start.getSessionId());
        assertEquals("scanned", scanned.getState());
        Request poll = requests.get(1);
        assertEquals("GET", poll.method());
        assertEquals("qrcodeapi.115.com", poll.url().host());
        assertEquals("/get/status/", poll.url().encodedPath());
        assertEquals("uid-1", poll.url().queryParameter("uid"));
        assertEquals("1700000000", poll.url().queryParameter("time"));
        assertEquals("sign-1", poll.url().queryParameter("sign"));

        Pan115Client.AuthPoll authorized = client.pollAuth(start.getSessionId());
        assertEquals("authorized", authorized.getState());
        Request exchange = requests.get(3);
        assertEquals("passportapi.115.com", exchange.url().host());
        assertEquals("/open/deviceCodeToToken", exchange.url().encodedPath());
        assertEquals("POST", exchange.method());
        FormBody exchangeForm = (FormBody) exchange.body();
        assertEquals("uid-1", formValue(exchangeForm, "uid"));
        String verifier = formValue(exchangeForm, "code_verifier");
        assertNotNull(verifier);
        assertTrue(verifier.length() >= 43 && verifier.length() <= 128);
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        String computed = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(sha256.digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        assertEquals(challenge, computed, "code_challenge 必须是 code_verifier 的 SHA-256 Base64URL");

        assertNotNull(store.token);
        assertEquals(CLIENT_ID, store.token.getClientId());
        assertEquals("access-1", store.token.getAccessToken());
        assertEquals("refresh-1", store.token.getRefreshToken());
        long expectedExpiry = System.currentTimeMillis() + 7200_000L;
        assertTrue(Math.abs(store.token.getExpiresAt() - expectedExpiry) < 60_000L);

        // 授权完成后会话应失效，不能再次换取凭证
        assertEquals("invalid", client.pollAuth(start.getSessionId()).getState());
        assertTrue(responses.isEmpty());
    }

    @Test
    void marksExpiredQrCodeAsInvalid() {
        reply(200, "{\"state\":1,\"code\":0,\"data\":{\"uid\":\"uid-1\",\"time\":1,\"qrcode\":\"qr\",\"sign\":\"s\"}}");
        reply(200, "{\"state\":0,\"data\":\"二维码已失效\"}");

        String sessionId = client.startAuth().getSessionId();
        Pan115Client.AuthPoll poll = client.pollAuth(sessionId);
        assertEquals("invalid", poll.getState());
        assertEquals("invalid", client.pollAuth(sessionId).getState());
        assertEquals(2, requests.size());
    }

    // ------------------------------------------------------------------ 云下载

    @Test
    void usesStoredAccessTokenDirectlyWhenStillFresh() throws Exception {
        store.token = new Pan115TokenStore.Token(CLIENT_ID, "valid-access", "refresh-old", System.currentTimeMillis() + 3600_000L);
        reply(200, TASK_EMPTY);
        reply(200, ADD_OK);

        assertEquals(ADDED, client.addMagnet(" test_001 ", MAGNET));

        assertEquals(2, requests.size());
        Request list = requests.get(0);
        assertEquals("GET", list.method());
        assertEquals("proapi.115.com", list.url().host());
        assertEquals("/open/offline/get_task_list", list.url().encodedPath());
        assertEquals("1", list.url().queryParameter("page"));
        assertEquals("Bearer valid-access", list.header("Authorization"));

        Request add = requests.get(1);
        assertEquals("POST", add.method());
        assertEquals("/open/offline/add_task_urls", add.url().encodedPath());
        assertEquals("Bearer valid-access", add.header("Authorization"));
        MultipartBody multipart = (MultipartBody) add.body();
        assertEquals(2, multipart.size());
        assertEquals("form-data; name=\"urls\"", multipart.part(0).headers().get("Content-Disposition"));
        Buffer content = new Buffer();
        multipart.part(0).body().writeTo(content);
        assertEquals(MAGNET, content.readUtf8());
        assertEquals("form-data; name=\"wp_path_id\"", multipart.part(1).headers().get("Content-Disposition"));
        content.clear();
        multipart.part(1).body().writeTo(content);
        assertEquals("0", content.readUtf8());
    }

    @Test
    void returnsAlreadyExistsWhenTaskNameContainsTheCode() {
        seedValidToken();
        reply(200, taskList(1, "[{\"name\":\"[Group] test_001 - 1080p\",\"status\":2}]"));

        assertEquals(ALREADY_EXISTS, client.addMagnet(CODE, MAGNET));
        assertEquals(1, requests.size());
        assertEquals("GET", requests.get(0).method());
    }

    @Test
    void returnsAlreadyExistsWhenTaskInfoHashMatchesTheMagnet() {
        seedValidToken();
        reply(200, taskList(1, "[{\"name\":\"Some unrelated release name\",\"status\":1,"
                + "\"info_hash\":\"" + HASH.toUpperCase() + "\"}]"));

        assertEquals(ALREADY_EXISTS, client.addMagnet(CODE, MAGNET));
        assertEquals(1, requests.size());
    }

    @Test
    void recognizesFc2NamingVariants() {
        seedValidToken();
        reply(200, taskList(1, "[{\"name\":\"[Group] ＦＣ２.１２３４５６.1080p\",\"status\":1}]"));

        assertEquals(ALREADY_EXISTS, client.addMagnet("FC2-PPV-123456", MAGNET));
        assertEquals(1, requests.size());
    }

    @Test
    void listsEveryPageAndReportsOnlyTasksThatAreDownloading() {
        seedValidToken();
        reply(200, taskList(1, "[{\"name\":\"[Group] test_001 - 1080p\",\"status\":1},"
                + "{\"name\":\"DONE-004 release\",\"status\":2}]", 2));
        reply(200, taskList(2, "[{\"name\":\"ALLOC-002\",\"status\":0},"
                + "{\"name\":\"FAILED-003\",\"status\":-1}]", 2));

        List<String> result = client.downloadingCodes(List.of("test-001", "ALLOC-002", "DONE-004",
                "FAIL-003", "MISSING-005", "test-001"));

        assertEquals(List.of("test-001", "ALLOC-002"), result);
        assertEquals(2, requests.size());
        assertEquals("1", requests.get(0).url().queryParameter("page"));
        assertEquals("2", requests.get(1).url().queryParameter("page"));
        assertEquals("Bearer access-valid", requests.get(1).header("Authorization"));
    }

    @Test
    void refreshesExpiredTokenBeforeCallingApiAndPersistsRotatedPair() {
        store.token = new Pan115TokenStore.Token(CLIENT_ID, "access-old", "refresh-old", System.currentTimeMillis() - 1000L);
        reply(200, "{\"state\":1,\"code\":0,\"message\":\"\",\"data\":{\"access_token\":\"access-2\","
                + "\"refresh_token\":\"refresh-2\",\"expires_in\":7200}}");
        reply(200, TASK_EMPTY);
        reply(200, ADD_OK);

        assertEquals(ADDED, client.addMagnet(CODE, MAGNET));

        assertEquals(3, requests.size());
        Request refresh = requests.get(0);
        assertEquals("POST", refresh.method());
        assertEquals("passportapi.115.com", refresh.url().host());
        assertEquals("/open/refreshToken", refresh.url().encodedPath());
        assertEquals("refresh-old", formValue((FormBody) refresh.body(), "refresh_token"));

        assertEquals("Bearer access-2", requests.get(1).header("Authorization"));
        assertEquals("Bearer access-2", requests.get(2).header("Authorization"));
        assertEquals("access-2", store.token.getAccessToken());
        assertEquals("refresh-2", store.token.getRefreshToken());
        assertEquals(CLIENT_ID, store.token.getClientId());
        assertTrue(store.token.getExpiresAt() > System.currentTimeMillis() + 7000_000L);
    }

    @Test
    void refreshesAndRetriesOnceWhenApiRejectsAccessToken() {
        seedValidToken();
        reply(401, "{\"state\":false,\"message\":\"access_token已过期\",\"code\":40140125,\"data\":[]}");
        reply(200, "{\"state\":1,\"code\":0,\"message\":\"\",\"data\":{\"access_token\":\"access-new\","
                + "\"refresh_token\":\"refresh-new\",\"expires_in\":7200}}");
        reply(200, TASK_EMPTY);
        reply(200, ADD_OK);

        assertEquals(ADDED, client.addMagnet(CODE, MAGNET));

        assertEquals(4, requests.size());
        assertEquals("Bearer access-valid", requests.get(0).header("Authorization"));
        assertEquals("/open/refreshToken", requests.get(1).url().encodedPath());
        assertEquals("refresh-valid", formValue((FormBody) requests.get(1).body(), "refresh_token"));
        assertEquals("Bearer access-new", requests.get(2).header("Authorization"));
        assertEquals("Bearer access-new", requests.get(3).header("Authorization"));
        assertEquals("access-new", store.token.getAccessToken());
        assertEquals("refresh-new", store.token.getRefreshToken());
    }

    @Test
    void usesCredentialsSavedByAnotherCallerWithoutRefreshingAgain() {
        // 请求带着旧 token 被拒，但读存盘时发现已被别处刷新成了新的有效凭证
        Pan115Client clientWithSwappingStore = new Pan115Client(CLIENT_ID, "0", objectMapper, new MemoryTokenStore() {
            private int loads;

            @Override
            public Pan115TokenStore.Token load() {
                loads++;
                return loads <= 1
                        ? new Pan115TokenStore.Token(CLIENT_ID, "access-old", "refresh-old", System.currentTimeMillis() + 3600_000L)
                        : new Pan115TokenStore.Token(CLIENT_ID, "access-new", "refresh-new", System.currentTimeMillis() + 3600_000L);
            }
        }, new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.add(chain.request());
            return responses.removeFirst().request(chain.request()).build();
        }).build());
        reply(401, "{\"code\":40140126,\"message\":\"access_token已失效\"}");
        reply(200, TASK_EMPTY);
        reply(200, ADD_OK);

        assertEquals(ADDED, clientWithSwappingStore.addMagnet(CODE, MAGNET));

        assertEquals(3, requests.size());
        assertEquals("Bearer access-old", requests.get(0).header("Authorization"));
        assertEquals("/open/offline/get_task_list", requests.get(1).url().encodedPath());
        assertEquals("Bearer access-new", requests.get(1).header("Authorization"));
        assertTrue(requests.stream().noneMatch(request -> request.url().encodedPath().endsWith("refreshToken")));
    }

    @Test
    void clearsStoredTokenWhenRefreshTokenIsRejected() {
        store.token = new Pan115TokenStore.Token(CLIENT_ID, "access-old", "refresh-old", System.currentTimeMillis() - 1000L);
        reply(401, "{\"state\":false,\"code\":40140120,\"message\":\"refresh_token已过期\",\"data\":[]}");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.addMagnet(CODE, MAGNET));
        assertTrue(error.getMessage().contains("重新扫码授权"));
        assertTrue(error.getMessage().contains("40140120"));
        assertNull(store.token);
        assertEquals(1, requests.size());
    }

    @Test
    void clearsStoredTokenAndStopsWhenTerminalAuthErrorIsReturnedFromApi() {
        seedValidToken();
        reply(401, "{\"state\":false,\"code\":40140116,\"message\":\"refresh_token已失效\"}");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.addMagnet(CODE, MAGNET));
        assertTrue(error.getMessage().contains("重新扫码授权"));
        assertNull(store.token);
        assertEquals(1, requests.size(), "终态错误不能再重试");
    }

    @Test
    void mapsQuotaExhaustedErrorFromTaskResult() {
        seedValidToken();
        reply(200, TASK_EMPTY);
        reply(200, "{\"state\":true,\"message\":\"\",\"code\":0,\"data\":[{\"state\":false,"
                + "\"code\":1000012,\"message\":\"\",\"url\":\"" + MAGNET + "\"}]}");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.addMagnet(CODE, MAGNET));
        assertTrue(error.getMessage().contains("云下载配额已用完"));
        assertTrue(error.getMessage().contains("1000012"));
        assertTrue(responses.isEmpty());
    }

    @Test
    void reportsUnauthorizedInsteadOfCallingTheApiWithoutTokens() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.addMagnet(CODE, MAGNET));
        assertTrue(error.getMessage().contains("扫码授权"));
        assertTrue(requests.isEmpty());
        assertTrue(client.downloadingCodes(List.of(CODE)).isEmpty());
        assertTrue(requests.isEmpty());
    }

    @Test
    void rejectsInvalidCodesAndMagnetsBeforeCallingTheApi() {
        assertThrows(IllegalArgumentException.class,
                () -> client.addMagnet(CODE, "https://example.test/file.torrent"));
        assertThrows(IllegalArgumentException.class, () -> client.addMagnet(CODE, MAGNET + "\n" + MAGNET));
        assertThrows(IllegalArgumentException.class, () -> client.addMagnet(CODE, "magnet:?"));
        assertThrows(IllegalArgumentException.class, () -> client.addMagnet(null, MAGNET));
        assertThrows(IllegalArgumentException.class, () -> client.addMagnet("TEST-001,extra-tag", MAGNET));
        assertTrue(requests.isEmpty());
    }

    @Test
    void unconfiguredClientReportsStatusAndNeverCallsTheApi() {
        Pan115Client unconfigured = new Pan115Client("  ", "0", objectMapper, store,
                new OkHttpClient.Builder().addInterceptor(chain -> {
                    throw new AssertionError("unconfigured 115 client must not send requests");
                }).build());
        Pan115Client.Status status = unconfigured.status();
        assertFalse(status.isConfigured());
        assertFalse(status.isAuthorized());
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> unconfigured.addMagnet(CODE, MAGNET));
        assertTrue(error.getMessage().contains("JAVSPY_PAN115_CLIENT_ID"));
        assertThrows(IllegalStateException.class, unconfigured::startAuth);
        assertTrue(unconfigured.downloadingCodes(List.of(CODE)).isEmpty());
    }

    // ------------------------------------------------------------------ 控制器

    @Test
    void servesStatusAuthAndDownload115Endpoints() throws Exception {
        store.token = new Pan115TokenStore.Token(CLIENT_ID, "access-valid", "refresh-valid", System.currentTimeMillis() + 3600_000L);
        QbittorrentClient qbittorrent = new QbittorrentClient("http://qbittorrent.example.test:8085", "u", "p",
                objectMapper, new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new AssertionError("qBittorrent should not be called in this test");
        }).build());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Pan115Controller(client),
                new MagnetDownloadController(qbittorrent, client)).build();

        mvc.perform(get("/javbus-api/pan115/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.configured").value(true))
                .andExpect(jsonPath("$.data.authorized").value(true));

        reply(200, TASK_EMPTY);
        reply(200, ADD_OK);
        mvc.perform(post("/javbus-api/magnets/download115")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", CODE, "magnet", MAGNET))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").value("ADDED"))
                .andExpect(jsonPath("$.message").value("已提交到 115 云下载"));
        assertEquals(2, requests.size());
    }

    @Test
    void servesAuthEndpoints() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Pan115Controller(client)).build();
        reply(200, "{\"state\":1,\"code\":0,\"message\":\"\",\"data\":{\"uid\":\"uid-1\",\"time\":1700000000,"
                + "\"qrcode\":\"qr-content\",\"sign\":\"sign-1\"}}");
        reply(200, "{\"state\":1,\"data\":{\"status\":1,\"msg\":\"已扫码，请确认\"}}");

        String body = mvc.perform(post("/javbus-api/pan115/auth/start"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.qrcode").value("qr-content"))
                .andExpect(jsonPath("$.data.sessionId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String sessionId = objectMapper.readTree(body).path("data").path("sessionId").asText();

        mvc.perform(get("/javbus-api/pan115/auth/poll").param("sessionId", sessionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.state").value("scanned"))
                .andExpect(jsonPath("$.data.message").value("已扫码，请确认"));
    }

    @Test
    void mergedDownloadingStatusIncludes115AndIgnoresItsFailures() throws Exception {
        store.token = new Pan115TokenStore.Token(CLIENT_ID, "access-valid", "refresh-valid", System.currentTimeMillis() + 3600_000L);
        QbittorrentClient qbittorrent = new QbittorrentClient("http://qbittorrent.example.test:8085", "u", "p",
                objectMapper, new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new AssertionError("qBittorrent should not call the network in this test");
        }).build()) {
            @Override
            public synchronized List<String> downloadingCodes(List<String> codes) {
                return codes.stream().filter("QBIT-001"::equals).collect(Collectors.toList());
            }
        };
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new MagnetDownloadController(qbittorrent, client)).build();
        reply(200, taskList(1, "[{\"name\":\"[Group] test_001 - 1080p\",\"status\":1},"
                + "{\"name\":\"OTHER-002\",\"status\":2}]"));

        mvc.perform(post("/javbus-api/magnets/downloading")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(List.of("QBIT-001", "test-001", "OTHER-002"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data", contains("QBIT-001", "test-001")));

        // 115 接口异常时不应让 qBittorrent 的下载状态一起失败
        reply(502, "bad gateway");
        mvc.perform(post("/javbus-api/magnets/downloading")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(List.of("QBIT-001", "test-001"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data", contains("QBIT-001")));
    }

    // ------------------------------------------------------------------ 辅助

    private void seedValidToken() {
        store.token = new Pan115TokenStore.Token(CLIENT_ID, "access-valid", "refresh-valid", System.currentTimeMillis() + 3600_000L);
    }

    private static String taskList(int page, String tasks) {
        return taskList(page, tasks, 1);
    }

    private static String taskList(int page, String tasks, int pageCount) {
        return "{\"state\":true,\"message\":\"\",\"code\":0,\"data\":{\"page\":" + page
                + ",\"page_count\":" + pageCount + ",\"count\":0,\"tasks\":" + tasks + "}}";
    }

    private static String formValue(FormBody form, String name) {
        for (int i = 0; i < form.size(); i++) {
            if (name.equals(form.name(i))) {
                return form.value(i);
            }
        }
        return null;
    }

    private Response.Builder reply(int code, String body) {
        Response.Builder response = new Response.Builder().protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture")
                .body(ResponseBody.create(body, MediaType.get("application/json")));
        responses.add(response);
        return response;
    }

    /** 测试用内存令牌存储，不依赖数据库。 */
    private static class MemoryTokenStore extends Pan115TokenStore {
        private Pan115TokenStore.Token token;
        private List<String> settings = List.of();

        @Override
        public List<String> loadSettings() { return settings; }

        @Override
        public void saveSettings(String id, String dir, boolean resetAuth) {
            settings = List.of(id, dir);
            if (resetAuth) clear();
        }

        MemoryTokenStore() {
            super(null);
        }

        @Override
        public Pan115TokenStore.Token load() {
            return token;
        }

        @Override
        public void save(Pan115TokenStore.Token token) {
            this.token = token;
        }

        @Override
        public void clear() {
            this.token = null;
        }
    }

}
