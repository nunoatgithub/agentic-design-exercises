package httpserver;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Buffered, byte-oriented reader for a single connection.
 *
 * <p>It owns the buffer so that bytes read ahead while scanning for a line
 * terminator are not lost when the body of the same request is read next.
 * All line reads are bounded to protect the server from unbounded memory use.
 */
final class HttpInput {

    private final InputStream in;
    private final byte[] buffer;
    private int position;
    private int limit;

    HttpInput(InputStream in, int bufferSize) {
        this.in = in;
        this.buffer = new byte[bufferSize];
    }

    /**
     * Reads a CRLF (or bare LF) terminated line, decoded as ISO-8859-1 so that
     * one byte maps to one char and no input is silently dropped.
     *
     * @return the line without its terminator, or {@code null} if the stream
     *         ended cleanly before any byte was read
     */
    String readLine(int maxBytes) throws IOException, HttpException {
        var line = new ByteArrayOutputStream(128);
        boolean sawAnyByte = false;
        while (true) {
            if (position >= limit) {
                limit = in.read(buffer, 0, buffer.length);
                position = 0;
                if (limit < 0) {
                    limit = 0;
                    if (!sawAnyByte) {
                        return null;
                    }
                    throw new EOFException("Connection closed in the middle of a line");
                }
            }
            sawAnyByte = true;
            byte b = buffer[position++];
            if (b == '\n') {
                byte[] bytes = line.toByteArray();
                int length = bytes.length;
                if (length > 0 && bytes[length - 1] == '\r') {
                    length--;
                }
                return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            }
            line.write(b);
            if (line.size() > maxBytes) {
                throw HttpException.badRequest("Request line or header line exceeds " + maxBytes + " bytes");
            }
        }
    }

    /** Reads exactly {@code target.length} bytes. */
    void readFully(byte[] target) throws IOException {
        int offset = 0;
        int buffered = limit - position;
        if (buffered > 0) {
            int copied = Math.min(buffered, target.length);
            System.arraycopy(buffer, position, target, 0, copied);
            position += copied;
            offset = copied;
        }
        while (offset < target.length) {
            int read = in.read(target, offset, target.length - offset);
            if (read < 0) {
                throw new EOFException("Connection closed before the request body was complete");
            }
            offset += read;
        }
    }

    /** Reads and throws away exactly {@code length} bytes (bounded by the caller). */
    void discard(int length) throws IOException {
        byte[] scratch = new byte[Math.min(length, 8192)];
        int remaining = length;
        while (remaining > 0) {
            int chunk = Math.min(remaining, scratch.length);
            int buffered = Math.min(limit - position, chunk);
            if (buffered > 0) {
                position += buffered;
                remaining -= buffered;
                chunk -= buffered;
                continue;
            }
            int read = in.read(scratch, 0, chunk);
            if (read < 0) {
                throw new EOFException("Connection closed before the request body was complete");
            }
            remaining -= read;
        }
    }
}
