package io.github.itsshahvez.warden.analyzer.build;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * The test-skipping configuration of one {@code pom.xml}, as unique element path → value. Shared by
 * {@link PomTestSkipAnalyzer} and the waiver hash ({@code SymbolHasher}).
 * <p>
 * Paths start at {@code project}; list elements carry their identity so every path is unique:
 * {@code profile[<id>]}, {@code plugin[<artifactId>]}, {@code execution[<id>|default]},
 * {@code exclude[<value>]}. Example:
 * {@code project/profiles/profile[ci]/build/plugins/plugin[maven-surefire-plugin]/configuration/skipTests}.
 * <p>
 * Facts collected (in the project and in every profile):
 * <ul>
 *   <li>{@code properties/skipTests|maven.test.skip|maven.test.failure.ignore|skipITs} = true;</li>
 *   <li>surefire/failsafe {@code configuration} (plugin level or per execution, in {@code build/plugins}
 *       and {@code build/pluginManagement/plugins}): {@code skipTests|skip|skipITs|skipExec|testFailureIgnore}
 *       = true (literal, or {@code ${prop}} that resolves to true in the profile or project properties);</li>
 *   <li>every {@code configuration/excludes/exclude} entry of those plugins.</li>
 * </ul>
 * Parsing is DOM with DOCTYPE, external entities and XInclude disabled (XXE-safe).
 */
public final class PomSkipConfig {

    static final Set<String> SKIP_PROPERTIES = Set.of("skipTests", "maven.test.skip", "maven.test.failure.ignore", "skipITs");
    static final Set<String> SKIP_CONFIG = Set.of("skipTests", "skip", "skipITs", "skipExec", "testFailureIgnore");
    static final Set<String> TEST_PLUGINS = Set.of("maven-surefire-plugin", "maven-failsafe-plugin");

    private PomSkipConfig() {
    }

    /** Element path → value (raw text, trimmed); empty if the XML cannot be parsed or is not a project. */
    public static Optional<Map<String, String>> facts(String xml) {
        Document doc;
        try {
            doc = builder().parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException | SAXException | IOException | RuntimeException e) {
            return Optional.empty();
        }
        Element project = doc.getDocumentElement();
        if (project == null || !"project".equals(name(project))) {
            return Optional.empty();
        }
        Map<String, String> out = new LinkedHashMap<>();
        Map<String, String> projectProps = properties(project);
        scope(project, "project", projectProps, out);
        Element profiles = child(project, "profiles");
        if (profiles != null) {
            int i = 0;
            for (Element profile : children(profiles, "profile")) {
                i++;
                Element id = child(profile, "id");
                String pid = id == null || text(id).isEmpty() ? "#" + i : text(id);
                Map<String, String> props = new LinkedHashMap<>(projectProps);
                props.putAll(properties(profile));
                scope(profile, "project/profiles/profile[" + pid + "]", props, out);
            }
        }
        return Optional.of(out);
    }

    /** project or one profile: its properties and its build plugins. */
    private static void scope(Element owner, String path, Map<String, String> props, Map<String, String> out) {
        Element properties = child(owner, "properties");
        if (properties != null) {
            for (Element p : children(properties, null)) {
                if (SKIP_PROPERTIES.contains(name(p)) && isTrue(text(p), props)) {
                    out.putIfAbsent(path + "/properties/" + name(p), text(p));
                }
            }
        }
        Element build = child(owner, "build");
        if (build == null) {
            return;
        }
        plugins(child(build, "plugins"), path + "/build/plugins", props, out);
        Element mgmt = child(build, "pluginManagement");
        if (mgmt != null) {
            plugins(child(mgmt, "plugins"), path + "/build/pluginManagement/plugins", props, out);
        }
    }

    private static void plugins(Element plugins, String path, Map<String, String> props, Map<String, String> out) {
        if (plugins == null) {
            return;
        }
        for (Element plugin : children(plugins, "plugin")) {
            Element artifact = child(plugin, "artifactId");
            String aid = artifact == null ? "" : text(artifact);
            if (!TEST_PLUGINS.contains(aid)) {
                continue;
            }
            String ppath = path + "/plugin[" + aid + "]";
            configuration(child(plugin, "configuration"), ppath + "/configuration", props, out);
            Element executions = child(plugin, "executions");
            if (executions != null) {
                for (Element exec : children(executions, "execution")) {
                    Element id = child(exec, "id");
                    String eid = id == null || text(id).isEmpty() ? "default" : text(id);
                    configuration(child(exec, "configuration"),
                            ppath + "/executions/execution[" + eid + "]/configuration", props, out);
                }
            }
        }
    }

    private static void configuration(Element cfg, String path, Map<String, String> props, Map<String, String> out) {
        if (cfg == null) {
            return;
        }
        for (Element e : children(cfg, null)) {
            if (SKIP_CONFIG.contains(name(e)) && isTrue(text(e), props)) {
                out.putIfAbsent(path + "/" + name(e), text(e));
            }
        }
        Element excludes = child(cfg, "excludes");
        if (excludes != null) {
            for (Element ex : children(excludes, "exclude")) {
                out.putIfAbsent(path + "/excludes/exclude[" + text(ex) + "]", text(ex));
            }
        }
    }

    private static Map<String, String> properties(Element owner) {
        Map<String, String> out = new LinkedHashMap<>();
        Element properties = child(owner, "properties");
        if (properties != null) {
            for (Element p : children(properties, null)) {
                out.put(name(p), text(p));
            }
        }
        return out;
    }

    /** {@code true} (any case), or {@code ${p}} where property p is true (one level). */
    static boolean isTrue(String value, Map<String, String> props) {
        String v = value.strip();
        if (v.startsWith("${") && v.endsWith("}")) {
            v = props.getOrDefault(v.substring(2, v.length() - 1), "").strip();
        }
        return v.toLowerCase(Locale.ROOT).equals("true");
    }

    private static DocumentBuilder builder() throws ParserConfigurationException {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        f.setNamespaceAware(true);
        DocumentBuilder b = f.newDocumentBuilder();
        b.setErrorHandler(new ErrorHandler() { // default handler prints to stderr
            @Override
            public void warning(SAXParseException e) {
            }

            @Override
            public void error(SAXParseException e) throws SAXException {
                throw e;
            }

            @Override
            public void fatalError(SAXParseException e) throws SAXException {
                throw e;
            }
        });
        return b;
    }

    private static String name(Node n) {
        return n.getLocalName() != null ? n.getLocalName() : n.getNodeName();
    }

    private static String text(Element e) {
        return e.getTextContent() == null ? "" : e.getTextContent().strip();
    }

    private static Element child(Element parent, String name) {
        List<Element> c = children(parent, name);
        return c.isEmpty() ? null : c.get(0);
    }

    /** Direct element children, optionally only those named {@code name}. */
    private static List<Element> children(Element parent, String name) {
        List<Element> out = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && (name == null || name.equals(name(e)))) {
                out.add(e);
            }
        }
        return out;
    }
}
