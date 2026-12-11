package httpserver;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Reads one HTTP/1.x request from a stream (RFC 9112). Any protocol violation is reported as an
 * {@link HttpException} carrying the appropriate 4xx/5xx status.
 */
final class HttpRequestParser {

    private static final String TOKEN_SPECIALS = "!#$%&'*+-.^_`|~";

    private final int maxHeaderBytes;
    private final int maxBodyBytes;

    HttpRequestParser(int maxHeaderBytes, int maxBodyBytes) {
        this.maxHeaderBytes = maxHeaderBytes;
        this.maxBodyBytes = maxBodyBytes;
    }

    /**
     * Parses a request.
     *
     * @return the request, or {@code null} if the stream ended before any request data
     * @throws HttpException if the request is malformed or exceeds the configured limits
     * @throws IOException if reading from the stream fails
     */
    HttpRequest parse(InputStream in) throws IOException {
        LineReader reader = new LineReader(in, maxHeaderBytes);

        // RFC 9112 §2.2: ignore at least one empty line before the request line.
        String requestLine;
        do {
            requestLine = reader.readLine(true);
            if (requestLine == null) {
                return null;
            }
        } while (requestLine.isEmpty());

        String[] parts = requestLine.split(" ", -1);
        if (parts.length != 3) {
            throw new HttpException(400, "Malformed request line");
        }
        String method = parts[0];
        String target = parts[1];
        String version = parts[2];

        if (!isToken(method)) {
            throw new HttpException(400, "Invalid method");
        }
        if (!version.matches("HTTP/\\d\\.\\d")) {
            throw new HttpException(400, "Invalid HTTP version");
        }
        if (!version.equals("HTTP/1.1") && !version.equals("HTTP/1.0")) {
            throw new HttpException(505, "Unsupported HTTP version");
        }

        String originForm = toOriginForm(target);
        int q = originForm.indexOf('?');
        String rawPath = q < 0 ? originForm : originForm.substring(0, q);
        String rawQuery = q < 0 ? "" : originForm.substring(q + 1);
        String path = UrlEncoding.decode(rawPath, false);
        Map<String, List<String>> queryParams = UrlEncoding.parseParams(rawQuery);

        Headers headers = readHeaders(reader);
        if (version.equals("HTTP/1.1") && !headers.contains("Host")) {
            throw new HttpException(400, "Missing Host header");
        }

        byte[] body = readBody(in, headers);

        Map<String, List<String>> formParams = Map.of();
        String mediaType = headers.first("Content-Type").orElse("").split(";", 2)[0].trim();
        if (mediaType.equalsIgnoreCase("application/x-www-form-urlencoded")) {
            formParams = UrlEncoding.parseParams(new String(body, StandardCharsets.ISO_8859_1));
        }

        return new HttpRequest(method, target, path, rawQuery, version, headers, body,
                queryParams, formParams);
    }

    /** Accepts origin-form ({@code /path?query}) and absolute-form ({@code http://host/path}). */
    private static String toOriginForm(String target) {
        for (int i = 0; i < target.length(); i++) {
            char c = target.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                throw new HttpException(400, "Invalid character in request target");
            }
        }
        if (target.startsWith("/")) {
            return target;
        }
        String lower = target.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            int pathStart = target.indexOf('/', target.indexOf("://") + 3);
            if (pathStart < 0) {
                int queryStart = target.indexOf('?');
                return queryStart < 0 ? "/" : "/" + target.substring(queryStart);
            }
            return target.substring(pathStart);
        }
        throw new HttpException(400, "Invalid request target");
    }

    private static Headers readHeaders(LineReader reader) throws IOException {
        Headers headers = new Headers();
        while (true) {
            String line = reader.readLine(false);
            if (line.isEmpty()) {
                return headers;
            }
            char first = line.charAt(0);
            if (first == ' ' || first == '\t') {
                throw new HttpException(400, "Obsolete header line folding is not supported");
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new HttpException(400, "Malformed header line");
            }
            String name = line.substring(0, colon);
            if (!isToken(name)) {
                throw new HttpException(400, "Invalid header name");
            }
            String value = trimOws(line.substring(colon + 1));
            if (!isValidHeaderValue(value)) {
                throw new HttpException(400, "Invalid header value");
            }
            headers.add(name, value);
        }
    }

    private byte[] readBody(InputStream in, Headers headers) throws IOException {
        if (headers.contains("Transfer-Encoding")) {
            throw new HttpException(501, "Transfer-Encoding is not supported");
        }
        List<String> lengths = headers.all("Content-Length");
        if (lengths.isEmpty()) {
            return new byte[0];
        }
        // Repeated or comma-separated values are allowed only if they are all identical.
        String length = null;
        for (String header : lengths) {
            for (String part : header.split(",", -1)) {
                String value = trimOws(part);
                if (length == null) {
                    length = value;
                } else if (!length.equals(value)) {
                    throw new HttpException(400, "Conflicting Content-Length values");
                }
            }
        }
        if (length.isEmpty() || !length.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new HttpException(400, "Invalid Content-Length");
        }
        String digits = length.replaceFirst("^0+(?=.)", "");
        if (digits.length() > 10 || Long.parseLong(digits) > maxBodyBytes) {
            throw new HttpException(413, "Request body too large");
        }
        int contentLength = Integer.parseInt(digits);
        byte[] body = in.readNBytes(contentLength);
        if (body.length < contentLength) {
            throw new HttpException(400, "Request body shorter than Content-Length");
        }
        return body;
    }

    static boolean isToken(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || TOKEN_SPECIALS.indexOf(c) >= 0;
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Header values may contain visible chars, SP, HTAB and obs-text, but no control chars. */
    static boolean isValidHeaderValue(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c < 0x20 && c != '\t') || c == 0x7F || c > 0xFF) {
                return false;
            }
        }
        return true;
    }

    private static String trimOws(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == ' ' || s.charAt(start) == '\t')) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == ' ' || s.charAt(end - 1) == '\t')) {
            end--;
        }
        return s.substring(start, end);
    }

    /** Reads CRLF- (or LF-) terminated lines as ISO-8859-1, enforcing a total byte budget. */
    private static final class LineReader {
        private final InputStream in;
        private int remaining;

        LineReader(InputStream in, int budget) {
            this.in = in;
            this.remaining = budget;
        }

        /** Returns the line without its terminator, or null on EOF before the first byte. */
        String readLine(boolean requestLine) throws IOException {
            StringBuilder sb = new StringBuilder();
            boolean sawAny = false;
            while (true) {
                int b = in.read();
                if (b == -1) {
                    if (!sawAny && requestLine) {
                        return null;
                    }
                    throw new HttpException(400, "Unexpected end of request");
                }
                sawAny = true;
                if (--remaining < 0) {
                    throw requestLine
                            ? new HttpException(414, "Request line too long")
                            : new HttpException(431, "Request headers too large");
                }
                if (b == '\n') {
                    int len = sb.length();
                    if (len > 0 && sb.charAt(len - 1) == '\r') {
                        sb.setLength(len - 1);
                    }
                    return sb.toString();
                }
                sb.append((char) b);
            }
        }
    }
}
