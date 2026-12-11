package httpserver;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict decoding of percent-encoded data ({@code application/x-www-form-urlencoded} and URL
 * paths). Malformed escapes or invalid UTF-8 result in {@code 400 Bad Request}.
 *
 * <p>Input strings are expected to hold raw octets as received on the wire, one char per byte
 * (i.e. decoded as ISO-8859-1), so that unescaped UTF-8 bytes are also handled correctly.
 */
final class UrlEncoding {

    private UrlEncoding() {
    }

    /**
     * Decodes {@code %XX} escapes and interprets the resulting bytes as UTF-8.
     *
     * @param plusAsSpace whether {@code +} means a space (true for query strings and form
     *     bodies, false for paths)
     */
    static String decode(String raw, boolean plusAsSpace) {
        byte[] bytes = new byte[raw.length()];
        int n = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%') {
                if (i + 2 >= raw.length()) {
                    throw new HttpException(400, "Malformed percent-encoding");
                }
                int hi = Character.digit(raw.charAt(i + 1), 16);
                int lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    throw new HttpException(400, "Malformed percent-encoding");
                }
                bytes[n++] = (byte) ((hi << 4) | lo);
                i += 2;
            } else if (c == '+' && plusAsSpace) {
                bytes[n++] = ' ';
            } else if (c > 0xFF) {
                throw new HttpException(400, "Invalid character in URL-encoded data");
            } else {
                bytes[n++] = (byte) c;
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, n))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new HttpException(400, "Invalid UTF-8 in URL-encoded data");
        }
    }

    /**
     * Parses {@code a=1&b=2&a=3} into an ordered, unmodifiable multi-map. A key without
     * {@code =} gets an empty value; empty segments are ignored.
     */
    static Map<String, List<String>> parseParams(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> params = new LinkedHashMap<>();
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = decode(eq < 0 ? pair : pair.substring(0, eq), true);
            String value = eq < 0 ? "" : decode(pair.substring(eq + 1), true);
            params.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
        }
        params.replaceAll((k, v) -> List.copyOf(v));
        return Collections.unmodifiableMap(params);
    }
}
