package org.holic.javspy.javbusapi.client;

import org.apache.commons.lang3.StringUtils;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 番号与任务名称的匹配规则，qBittorrent 与 115 云下载共用，保证两边判定「已存在」的口径一致。
 */
final class FilmCodes {

    private static final Pattern FILM_CODE = Pattern.compile("[A-Z0-9]+(?:[ ._-]+[A-Z0-9]+)*");
    private static final String CODE_SEPARATOR = "[ ._-]*";

    private FilmCodes() {
    }

    /**
     * 规范化番号：全角转半角、去首尾空白、转大写，并把分隔符统一成 '-'。
     * 非法入参返回 null。
     */
    static String normalizeCode(String code) {
        String normalized = Normalizer.normalize(StringUtils.trimToEmpty(code), Normalizer.Form.NFKC)
                .trim().toUpperCase(Locale.ROOT);
        if (normalized.length() > 64 || !FILM_CODE.matcher(normalized).matches()) {
            return null;
        }
        return normalized.replaceAll("[ ._-]+", "-");
    }

    /**
     * 生成用于在任务名称中查找番号的宽松正则（兼容 FC2 的各种写法与分隔符）。
     */
    static Pattern titleCodePattern(String filmCode) {
        String expression = String.join(CODE_SEPARATOR, filmCode.split("-"));
        if (filmCode.matches("FC2(?:-PPV)?-[0-9]+")) {
            expression = "FC2(?:" + CODE_SEPARATOR + "PPV)?" + CODE_SEPARATOR
                    + StringUtils.substringAfterLast(filmCode, "-");
        }
        return Pattern.compile("(?<![A-Z0-9])" + expression + "(?![A-Z0-9])", Pattern.CASE_INSENSITIVE);
    }

    /**
     * 任务名称统一做 NFKC 规范化，便于匹配全角字符。
     */
    static String normalizeText(String text) {
        return Normalizer.normalize(StringUtils.trimToEmpty(text), Normalizer.Form.NFKC);
    }
}
