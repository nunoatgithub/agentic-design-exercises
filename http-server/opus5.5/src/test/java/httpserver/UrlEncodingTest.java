package httpserver;

import static testing.Assert.assertEquals;
import static testing.Assert.assertThrows;

import java.util.List;
import java.util.Map;
import testing.Test;

class UrlEncodingTest {

    @Test
    void decodesPercentEscapesAndPlus() {
        assertEquals("a b c", UrlEncoding.decode("a%20b+c", true));
        assertEquals("a+b", UrlEncoding.decode("a+b", false));
        assertEquals("50%", UrlEncoding.decode("50%25", true));
        assertEquals("&=?", UrlEncoding.decode("%26%3d%3F", true));
    }

    @Test
    void decodesUtf8() {
        assertEquals("café ☕", UrlEncoding.decode("caf%C3%A9+%E2%98%95", true));
    }

    @Test
    void rejectsMalformedEscapes() {
        for (String bad : List.of("%", "%2", "abc%", "%zz", "%2g", "%C3", "%FF")) {
            HttpException e = assertThrows(HttpException.class, () -> UrlEncoding.decode(bad, true));
            assertEquals(400, e.status());
        }
    }

    @Test
    void parsesParameters() {
        Map<String, List<String>> p = UrlEncoding.parseParams("a=1&b=two+words&a=3&flag&&empty=&x%3Dy=z%26");
        assertEquals(List.of("1", "3"), p.get("a"));
        assertEquals(List.of("two words"), p.get("b"));
        assertEquals(List.of(""), p.get("flag"));
        assertEquals(List.of(""), p.get("empty"));
        assertEquals(List.of("z&"), p.get("x=y"));
        assertEquals(List.of("a", "b", "flag", "empty", "x=y"), List.copyOf(p.keySet()));
    }

    @Test
    void parsesEmptyInput() {
        assertEquals(Map.of(), UrlEncoding.parseParams(""));
        assertEquals(Map.of(), UrlEncoding.parseParams(null));
    }
}
