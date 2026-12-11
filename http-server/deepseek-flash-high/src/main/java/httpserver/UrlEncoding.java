package httpserver;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict application/x-www-form-urlencoded decoding.
 *
 * <p>Decoding works on bytes: percent escapes are expanded first, literal
 * characters are encoded as UTF-8, and the resulting byte sequence is decoded
 * as UTF-8 with errors reported rather than silently replaced. Malformed
 * escapes and invalid UTF-8 therefore become 400 responses instead of
 * corrupted parameters.
 */
final class UrlEncoding {

    private UrlEncoding() {
    }

    /**
     * @param raw         the encoded text (never null)
     * @param plusAsSpace whether '+' means a space, as in query strings and
     *                    form bodies (it does not in URL paths)
     */
    static String decode(String raw, boolean plusAsSpace) throws HttpException {
        if (raw.indexOf('%') < 0 && (!plusAsSpace || raw.indexOf('+') < 0)) {
            return raw;
        }
        var bytes = new ByteArrayOutputStream(raw.length());
        int index = 0;
        while (index < raw.length()) {
            char c = raw.charAt(index);
            if (c == '%') {
                if (index + 2 >= raw.length()) {
                    throw HttpException.badRequest("Truncated percent-escape in: " + abbreviate(raw));
                }
                int high = hexValue(raw.charAt(index + 1));
                int low = hexValue(raw.charAt(index + 2));
                if (high < 0 || low < 0) {
                    throw HttpException.badRequest("Invalid percent-escape in: " + abbreviate(raw));
                }
                bytes.write((high << 4) | low);
                index += 3;
            } else if (c == '+' && plusAsSpace) {
                bytes.write(' ');
                index++;
            } else {
                int start = index;
                while (index < raw.length()) {
                    char next = raw.charAt(index);
                    if (next == '%' || (plusAsSpace && next == '+')) {
                        break;
                    }
                    index++;
                }
                bytes.writeBytes(raw.substring(start, index).getBytes(StandardCharsets.UTF_8));
            }
        }
        return decodeUtf8(bytes.toByteArray());
    }

    /** Parses {@code a=1&b=2} into an insertion-ordered multimap. */
    static Map<String, List<String>> parseForm(String raw) throws HttpException {
        Map<String, List<String>> parameters = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return parameters;
        }
        for (String pair : raw.split("&", -1)) {
            if (pair.isEmpty()) {
                continue;
            }
            int equals = pair.indexOf('=');
            String name = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            parameters.computeIfAbsent(decode(name, true), key -> new ArrayList<>(1))
                    .add(decode(value, true));
        }
        return parameters;
    }

    private static String decodeUtf8(byte[] bytes) throws HttpException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw HttpException.badRequest("Percent-encoded bytes are not valid UTF-8");
        }
    }

    private static int hexValue(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    private static String abbreviate(String value) {
        return value.length() <= 60 ? value : value.substring(0, 60) + "...";
    }
}
