package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * The BOM has no parent (importing it must bring none of our own versions into a user's build), so
 * nothing in Maven keeps it in step with the modules. This checks it instead. It lives in core
 * because every build runs core's tests, and the BOM has no code of its own to test.
 */
class BomTest {

    private static final Path ROOT = Path.of("..");

    @Test
    void hasTheProjectsVersion() throws Exception {
        Element parent = read(ROOT.resolve("pom.xml"));
        Element bom = read(ROOT.resolve("verdict4j-bom/pom.xml"));

        assertEquals(child(parent, "groupId"), child(bom, "groupId"), "the BOM's groupId");
        assertEquals(child(parent, "version"), child(bom, "version"),
                "the BOM's version; set it in verdict4j-bom/pom.xml along with the others");
    }

    // Every module is published, so every module but the BOM belongs in it, except the Maven
    // plugin: importing a BOM sets the versions of dependencies, never of plugins, so listing it
    // would look as if it did. A module that isn't published would have to be left out on purpose.
    @Test
    void managesEveryPublishedModuleAtTheProjectsVersion() throws Exception {
        Element parent = read(ROOT.resolve("pom.xml"));
        Element bom = read(ROOT.resolve("verdict4j-bom/pom.xml"));

        List<String> published = new ArrayList<>(texts(elements(parent, "modules", "module")));
        published.remove("verdict4j-bom");
        published.removeIf(module -> {
            try {
                List<Element> packaging = elements(read(ROOT.resolve(module + "/pom.xml")), "packaging");
                return !packaging.isEmpty() && packaging.get(0).getTextContent().trim().equals("maven-plugin");
            } catch (Exception e) {
                throw new IllegalStateException(module, e);
            }
        });

        List<Element> managed = elements(bom, "dependencyManagement", "dependencies", "dependency");
        assertEquals(published, managed.stream().map(d -> child(d, "artifactId")).toList(),
                "the modules in verdict4j-bom/pom.xml, in the parent's order");
        for (Element dependency : managed) {
            assertEquals(child(parent, "groupId"), child(dependency, "groupId"), child(dependency, "artifactId"));
            assertEquals("${project.version}", child(dependency, "version"), child(dependency, "artifactId"));
        }
    }

    private static Element read(Path pom) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document document = factory.newDocumentBuilder().parse(pom.toFile());
        return document.getDocumentElement();
    }

    private static String child(Element element, String name) {
        List<Element> found = elements(element, name);
        assertEquals(1, found.size(), () -> "one <" + name + "> in <" + element.getTagName() + ">");
        return found.get(0).getTextContent().trim();
    }

    /** Direct children along the path, so a <version> inside <parent> or <plugin> never counts. */
    private static List<Element> elements(Element element, String... path) {
        List<Element> level = List.of(element);
        for (String name : path) {
            List<Element> next = new ArrayList<>();
            for (Element e : level) {
                for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
                    if (n instanceof Element child && child.getTagName().equals(name)) {
                        next.add(child);
                    }
                }
            }
            level = next;
        }
        return level;
    }

    private static List<String> texts(List<Element> elements) {
        return elements.stream().map(e -> e.getTextContent().trim()).toList();
    }
}
