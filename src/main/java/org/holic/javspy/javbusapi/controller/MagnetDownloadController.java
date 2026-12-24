package org.holic.javspy.javbusapi.controller;

import org.holic.javspy.javbusapi.client.QbittorrentClient;
import org.holic.javspy.javbusapi.client.QbittorrentClient.AddResult;
import org.holic.javspy.javbusapi.client.Pan115Client;
import org.holic.javspy.misc.WebResult;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
public class MagnetDownloadController {

    private final QbittorrentClient qbittorrent;
    private final Pan115Client pan115;

    public MagnetDownloadController(QbittorrentClient qbittorrent, Pan115Client pan115) {
        this.qbittorrent = qbittorrent;
        this.pan115 = pan115;
    }

    @PostMapping(path = "/javbus-api/magnets/downloading", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WebResult<List<String>> downloading(@RequestBody List<String> codes) {
        List<String> result = new ArrayList<>();
        try {
            result.addAll(qbittorrent.downloadingCodes(codes));
        } catch (IllegalStateException e) {
            return new WebResult<>(false, e.getMessage());
        }
        // 115 是附加下载通道：其状态读取失败不应影响 qBittorrent 的「正在下载」标记
        try {
            for (String code : pan115.downloadingCodes(codes)) {
                if (!result.contains(code)) {
                    result.add(code);
                }
            }
        } catch (RuntimeException ignored) {
            // 忽略 115 的状态读取异常（未授权、网络或接口异常）
        }
        return new WebResult<>(true, result, null);
    }

    @PostMapping(path = "/javbus-api/magnets/download", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WebResult<AddResult> download(@RequestBody Map<String, String> request) {
        try {
            AddResult result = qbittorrent.addMagnet(request.get("code"), request.get("magnet"));
            String message = result == AddResult.ALREADY_EXISTS ? "已存在" : "已提交到 qBittorrent";
            return new WebResult<>(true, result, message);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return new WebResult<>(false, e.getMessage());
        }
    }
}
