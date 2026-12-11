package httpserver;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A deliberately tiny test harness: the project must not depend on JUnit or
 * any other external library, so tests are plain Java methods registered here.
 */
final class TestRunner {

    @FunctionalInterface
    interface Body {
        void run() throws Exception;
    }

    private record Test(String name, Body body) {
    }

    private final List<Test> tests = new ArrayList<>();

    void test(String name, Body body) {
        tests.add(new Test(Objects.requireNonNull(name), Objects.requireNonNull(body)));
    }

    int run() {
        System.out.println("Running " + tests.size() + " tests");
        List<String> failures = new ArrayList<>();
        int passed = 0;
        long started = System.nanoTime();

        for (Test test : tests) {
            try {
                test.body().run();
                passed++;
                System.out.println("  PASS  " + test.name());
            } catch (Throwable failure) {
                failures.add(test.name());
                System.out.println("  FAIL  " + test.name() + " -> " + failure);
                failure.printStackTrace(System.out);
            }
        }

        long durationMillis = (System.nanoTime() - started) / 1_000_000;
        System.out.println();
        System.out.printf("%d passed, %d failed (%d ms)%n", passed, failures.size(), durationMillis);
        return failures.isEmpty() ? 0 : 1;
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static void equal(Object expected, Object actual, String what) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
