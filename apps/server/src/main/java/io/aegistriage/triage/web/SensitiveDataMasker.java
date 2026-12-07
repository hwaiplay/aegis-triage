package io.aegistriage.triage.web;

import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

final class SensitiveDataMasker {

    private static final Set<String> SECRET_KEYS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "apikey", "authorization",
            "cookie", "credential", "privatekey", "email", "phone", "telephone", "mobile",
            "residentnumber", "residentid", "residentregistrationnumber", "rrn", "ssn",
            "주민등록번호", "주민번호", "전화번호", "비밀번호", "이메일");
    private static final Pattern ASSIGNMENT = Pattern.compile(
            "([\"']?)([\\p{L}][\\p{L}\\p{N}_-]{0,63})\\1\\s*[:=]\\s*");
    private static final Pattern QUERY = Pattern.compile("([?&;])([^=&#\\s]{1,192})=([^&#\\s]*)");
    private static final Pattern AUTH = Pattern.compile("(?i)\\b(?:Bearer|Basic)\\s+[^\\s,;\"'<>]+");
    private static final Pattern JWT = Pattern.compile(
            "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    private static final Pattern PROVIDER_KEY = Pattern.compile(
            "\\b(?:sk-[A-Za-z0-9_-]{12,}|gh[pousr]_[A-Za-z0-9_]{12,}"
                    + "|github_pat_[A-Za-z0-9_]{12,}|xox[baprs]-[A-Za-z0-9-]{10,}|AKIA[A-Z0-9]{16})\\b");
    private static final Pattern SLACK_WEBHOOK = Pattern.compile(
            "(?i)https://hooks\\.slack\\.com/services/[^\\s\"'<>]+");
    private static final Pattern EMAIL = Pattern.compile(
            "(?<![\\w.+-])[A-Za-z0-9.!#$%&'*+/=?^_\\x60{|}~-]{1,64}@[A-Za-z0-9.-]+\\.[A-Za-z]{2,63}");
    private static final Pattern PHONE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:\\+?82[- .]?(?:0)?(?:1[016789]|2|[3-6][1-5])|0(?:1[016789]|2|[3-6][1-5]))"
                    + "[- .]?\\d{3,4}[- .]?\\d{4}"
                    + "(?![\\p{L}\\p{N}])");
    private static final Pattern INTERNATIONAL_PHONE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])\\+[1-9]\\d{0,2}[- .]?(?:\\d[- .]?){6,11}\\d(?![\\p{L}\\p{N}])");
    private static final Pattern RESIDENT = Pattern.compile("(?<!\\d)\\d{6}[- ]?[1-8]\\d{6}(?!\\d)");
    private static final Pattern USER_INFO = Pattern.compile("(?i)([a-z][a-z0-9+.-]{0,31}://)[^/\\s]+@");

    boolean sensitiveKey(String key) {

        String normalized = normalizedKey(key);
        return SECRET_KEYS.stream().anyMatch(keyPart -> keyPart.length() <= 3
                ? normalized.endsWith(keyPart) : normalized.contains(keyPart));
    }

    String mask(String text, String knownKey) {

        String result = knownKey.isEmpty() ? text : text.replace(knownKey, "***");
        result = headers(result);
        result = AUTH.matcher(result).replaceAll("***");
        Matcher query = QUERY.matcher(result);
        StringBuilder buffer = new StringBuilder();
        while (query.find()) {
            String decodedKey = decode(query.group(2));
            String decodedValue = decode(query.group(3));
            String safeValue = plain(assignments(AUTH.matcher(decodedValue).replaceAll("***")), knownKey);
            boolean unsafe = sensitiveKey(decodedKey) || !safeValue.equals(decodedValue);
            query.appendReplacement(buffer, Matcher.quoteReplacement(
                    query.group(1) + query.group(2) + "=" + (unsafe ? "***" : query.group(3))));
        }
        query.appendTail(buffer);
        result = assignments(buffer.toString());
        return plain(result, knownKey);
    }

    private String headers(String value) {

        StringBuilder result = new StringBuilder(value.length());
        Matcher header = ASSIGNMENT.matcher(value);
        int copied = 0;
        while (header.find()) {
            String key = normalizedKey(header.group(2));
            if (header.start() < copied || !(key.contains("authorization") || key.contains("cookie"))) {
                continue;
            }
            int end = secretEnd(value, header.end());
            while (end < value.length() && value.charAt(end) != '\r' && value.charAt(end) != '\n') {
                end++;
            }
            while (end < value.length()) {
                int next = end + 1;
                if (value.charAt(end) == '\r' && next < value.length() && value.charAt(next) == '\n') {
                    next++;
                }
                if (next == value.length() || value.charAt(next) != ' ' && value.charAt(next) != '\t') {
                    break;
                }
                end = next;
                while (end < value.length() && value.charAt(end) != '\r' && value.charAt(end) != '\n') {
                    end++;
                }
            }
            result.append(value, copied, header.start()).append("***");
            copied = end;
        }
        return result.append(value, copied, value.length()).toString();
    }

    private String normalizedKey(String key) {

        return Normalizer.normalize(key, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    JsonNode maskTree(JsonNode node, String knownKey) {

        if (node.isObject()) {
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            node.properties().forEach(entry -> {
                String safeKey = mask(entry.getKey(), knownKey);
                result.set(safeKey, sensitiveKey(entry.getKey())
                        ? JsonNodeFactory.instance.stringNode("***") : maskTree(entry.getValue(), knownKey));
            });
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = JsonNodeFactory.instance.arrayNode();
            node.forEach(value -> result.add(maskTree(value, knownKey)));
            return result;
        }
        if (node.isTextual()) {
            return JsonNodeFactory.instance.stringNode(mask(node.stringValue(), knownKey));
        }
        if (node.isNumber() && numericPii(node)) {
            return JsonNodeFactory.instance.stringNode("***");
        }
        return node.deepCopy();
    }

    private boolean numericPii(JsonNode node) {

        if ((node.isDouble() || node.isFloat()) && !Double.isFinite(node.doubleValue())) {
            return false;
        }
        BigDecimal number = node.decimalValue().abs();
        long digits = (long) number.precision() - number.scale();
        // 부호·소수 접미부로 PII를 우회하지 않되 큰 지수는 정수 변환 전에 차단.
        if (digits < 10 || digits > 13) {
            return false;
        }
        String value = number.toBigInteger().toString();
        return PHONE.matcher(value).matches() || RESIDENT.matcher(value).matches();
    }

    private String plain(String value, String knownKey) {

        String result = knownKey.isEmpty() ? value : value.replace(knownKey, "***");
        result = USER_INFO.matcher(result).replaceAll("$1***@");
        result = JWT.matcher(result).replaceAll("***");
        result = PROVIDER_KEY.matcher(result).replaceAll("***");
        result = SLACK_WEBHOOK.matcher(result).replaceAll("***");
        result = EMAIL.matcher(result).replaceAll("***");
        result = PHONE.matcher(result).replaceAll("***");
        result = INTERNATIONAL_PHONE.matcher(result).replaceAll("***");
        result = RESIDENT.matcher(result).replaceAll("***");
        return result;
    }

    private String assignments(String value) {

        Matcher matcher = ASSIGNMENT.matcher(value);
        StringBuilder result = new StringBuilder();
        int copied = 0;
        while (matcher.find()) {
            if (matcher.start() < copied || !sensitiveKey(matcher.group(2))) {
                continue;
            }
            int end = secretEnd(value, matcher.end());
            result.append(value, copied, matcher.end()).append("***");
            copied = end;
        }
        return result.append(value, copied, value.length()).toString();
    }

    private int secretEnd(String value, int start) {

        if (start >= value.length()) {
            return start;
        }
        char first = value.charAt(start);
        if (first == '"' || first == '\'') {
            boolean escaped = false;
            for (int index = start + 1; index < value.length(); index++) {
                char current = value.charAt(index);
                if (!escaped && current == first) {
                    return index + 1;
                }
                escaped = !escaped && current == '\\';
            }
            return value.length();
        }
        // 명시적 비밀 컨테이너는 개행·미종결 내부 값까지 진단 문자열 끝으로 폐기.
        if (first == '{' || first == '[') {
            return value.length();
        }
        int index = start;
        while (index < value.length() && value.charAt(index) != '\n' && value.charAt(index) != '\r'
                && ",;&".indexOf(value.charAt(index)) < 0) {
            index++;
        }
        return index;
    }

    private String decode(String value) {

        try {
            String decoded = URLDecoder.decode(value, StandardCharsets.UTF_8);
            return URLDecoder.decode(decoded, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            return value;
        }
    }
}
