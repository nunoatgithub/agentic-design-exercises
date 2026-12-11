package testing;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Comparator;

/** Runs {@link Test} methods of the classes named on the command line; exits 1 on failure. */
public final class TestRunner {

    public static void main(String[] classNames) throws Exception {
        int passed = 0;
        int failed = 0;
        for (String className : classNames) {
            Class<?> type = Class.forName(className);
            System.out.println(type.getSimpleName());
            Method[] methods = type.getDeclaredMethods();
            Arrays.sort(methods, Comparator.comparing(Method::getName));
            for (Method method : methods) {
                if (!method.isAnnotationPresent(Test.class)) {
                    continue;
                }
                method.setAccessible(true);
                try {
                    var constructor = type.getDeclaredConstructor();
                    constructor.setAccessible(true);
                    method.invoke(constructor.newInstance());
                    passed++;
                    System.out.println("  PASS " + method.getName());
                } catch (InvocationTargetException e) {
                    failed++;
                    System.out.println("  FAIL " + method.getName() + ": " + e.getCause());
                    e.getCause().printStackTrace(System.out);
                }
            }
        }
        System.out.printf("%n%d passed, %d failed%n", passed, failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
