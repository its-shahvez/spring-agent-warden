package io.github.itsshahvez.warden.runner;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Reads {@code TEST-*.xml}. Each {@code <testcase>} with a {@code <failure>} or {@code <error>} child
 * becomes a {@link TestFailure}. {@code <flakyFailure>}/{@code <flakyError>} (passed on rerun),
 * {@code <rerunFailure>} and {@code <skipped>} are ignored. DOCTYPEs are rejected (no XXE).
 */
public final class SurefireXmlParser {

    private SurefireXmlParser() {
    }

    /** @throws IllegalArgumentException when the file is not well-formed report XML */
    public static List<TestFailure> parse(Path xml) throws IOException {
        try (InputStream in = Files.newInputStream(xml)) {
            return parse(in, xml.getFileName().toString());
        }
    }

    public static List<TestFailure> parse(InputStream in, String name) throws IOException {
        Document doc;
        try {
            doc = builder().parse(in);
        } catch (SAXException e) {
            throw new IllegalArgumentException("malformed Surefire report " + name + ": " + e.getMessage(), e);
        }
        List<TestFailure> out = new ArrayList<>();
        NodeList cases = doc.getElementsByTagName("testcase");
        for (int i = 0; i < cases.getLength(); i++) {
            Element tc = (Element) cases.item(i);
            String cls = tc.getAttribute("classname");
            String method = tc.getAttribute("name");
            for (Node n = tc.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (!(n instanceof Element child)) {
                    continue;
                }
                TestFailure.Kind kind = switch (child.getTagName()) {
                    case "failure" -> TestFailure.Kind.FAILURE;
                    case "error" -> TestFailure.Kind.ERROR;
                    default -> null;
                };
                if (kind == null) {
                    continue;
                }
                out.add(new TestFailure(cls.isEmpty() ? "(unknown)" : cls, method.isEmpty() ? "(unknown)" : method, kind,
                        child.getAttribute("type"), child.getAttribute("message"), child.getTextContent().strip(), null));
                break; // one entry per test case
            }
        }
        return out;
    }

    private static DocumentBuilder builder() {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            f.setNamespaceAware(false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(null);
            return b;
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("XML parser unavailable", e);
        }
    }
}
