package io.github.itsshahvez.warden.runner;

import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;

/** Locates files under {@code src/test/resources/surefire-samples/}. */
public final class Samples {

    public static final String ORDER_IT = "TEST-com.example.orders.OrderServiceIT.xml";
    public static final String PRICE = "TEST-com.example.orders.PriceCalculatorTest.xml";
    public static final String CONTROLLER = "TEST-com.example.orders.web.OrderControllerTest.xml";
    public static final String COMPILE_OUTPUT = "maven-compile-error.txt";

    private Samples() {
    }

    public static Path path(String name) {
        URL url = Samples.class.getResource("/surefire-samples/" + name);
        if (url == null) {
            throw new IllegalArgumentException("no sample " + name);
        }
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
