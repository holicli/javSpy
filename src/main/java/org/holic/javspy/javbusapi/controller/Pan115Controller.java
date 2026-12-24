package org.holic.javspy.javbusapi.controller;

import org.holic.javspy.javbusapi.client.Pan115Client;
import org.holic.javspy.javbusapi.client.Pan115Client.AddResult;
import org.holic.javspy.javbusapi.client.Pan115Client.AuthPoll;
import org.holic.javspy.javbusapi.client.Pan115Client.AuthStart;
import org.holic.javspy.javbusapi.client.Pan115Client.Status;
import org.holic.javspy.misc.WebResult;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 115 云下载：授权状态、扫码授权与提交下载。所有接口统一返回 WebResult。
 */
@RestController
public class Pan115Controller {

    private final Pan115Client pan115;

    public Pan115Controller(Pan115Client pan115) {
        this.pan115 = pan115;
    }

    @GetMapping("/javbus-api/pan115/config")
    public WebResult<Map<String, Object>> config() {
        try {
            return new WebResult<>(true, pan115.settings(), null);
        } catch (RuntimeException e) {
            return new WebResult<>(false, "读取 115 配置失败，请检查数据库和建表权限");
        }
    }

    @PostMapping(path = "/javbus-api/pan115/config", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WebResult<Map<String, Object>> saveConfig(@RequestBody Map<String, String> request) {
        try {
            return new WebResult<>(true, pan115.saveSettings(request.get("clientId"), request.get("saveDirId")), null);
        } catch (IllegalArgumentException e) {
            return new WebResult<>(false, e.getMessage());
        } catch (RuntimeException e) {
            return new WebResult<>(false, "保存 115 配置失败，请检查数据库权限");
        }
    }

    @GetMapping("/javbus-api/pan115/status")
    public WebResult<Status> status() {
        try {
            return new WebResult<>(true, pan115.status(), null);
        } catch (RuntimeException e) {
            return new WebResult<>(false, e.getMessage());
        }
    }

    @PostMapping("/javbus-api/pan115/auth/start")
    public WebResult<AuthStart> startAuth() {
        try {
            return new WebResult<>(true, pan115.startAuth(), null);
        } catch (RuntimeException e) {
            return new WebResult<>(false, e.getMessage());
        }
    }

    @GetMapping("/javbus-api/pan115/auth/poll")
    public WebResult<AuthPoll> pollAuth(@RequestParam(value = "sessionId", required = false) String sessionId) {
        try {
            return new WebResult<>(true, pan115.pollAuth(sessionId), null);
        } catch (RuntimeException e) {
            return new WebResult<>(false, e.getMessage());
        }
    }

    @PostMapping(path = "/javbus-api/magnets/download115", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WebResult<AddResult> download(@RequestBody Map<String, String> request) {
        try {
            AddResult result = pan115.addMagnet(request.get("code"), request.get("magnet"));
            String message = result == AddResult.ALREADY_EXISTS ? "115 中已存在" : "已提交到 115 云下载";
            return new WebResult<>(true, result, message);
        } catch (RuntimeException e) {
            return new WebResult<>(false, e.getMessage());
        }
    }
}
