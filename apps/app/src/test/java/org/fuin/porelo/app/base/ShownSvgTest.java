package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * An SVG a task shows is written anew from an allowlist: none of its active parts is handed on,
 * nothing it names is fetched, and the forms that could reach outside it or grow without bound are
 * refused whole.
 *
 * <p>A listener on this machine stands for every address an SVG names; it must see no request.
 */
class ShownSvgTest {

    private static final String HEAD =
            "<svg xmlns=\"http://www.w3.org/2000/svg\""
                    + " xmlns:xlink=\"http://www.w3.org/1999/xlink\" width=\"40\" height=\"30\">";

    /** The shape every crafted SVG holds, which must stay. */
    private static final String KEPT =
            "<rect id=\"keep\" width=\"10\" height=\"10\" fill=\"red\"/>";

    /** The bound every clean here has, as large as a project allows by default. */
    private static final long LIMIT = 8L * 1024 * 1024;

    private HttpServer listener;
    private final AtomicInteger requests = new AtomicInteger();
    private String host;

    @BeforeEach
    void listen() throws Exception {
        listener = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        listener.createContext(
                "/",
                exchange -> {
                    requests.incrementAndGet();
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                });
        listener.start();
        host = "127.0.0.1:" + listener.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        listener.stop(0);
    }

    private static byte[] utf8(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String cleanedText(final String svg) {
        final ShownSvg.Outcome outcome = ShownSvg.clean(utf8(svg), LIMIT);
        assertThat(outcome)
                .as("cleaned, not refused: %s", outcome)
                .isInstanceOf(ShownSvg.Cleaned.class);
        return new String(((ShownSvg.Cleaned) outcome).bytes(), StandardCharsets.UTF_8);
    }

    private static ShownSvg.Outcome clean(final String svg) {
        return ShownSvg.clean(utf8(svg), LIMIT);
    }

    /**
     * A PNG of 2 by 2 pixels as {@link ShownPicture#read} keeps one: its signature, IHDR with room
     * for its CRC, and the head of a chunk after it, 45 bytes.
     */
    private static byte[] png() {
        final ByteBuffer png = ByteBuffer.allocate(45);
        png.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13})
                .put("IHDR".getBytes(StandardCharsets.US_ASCII))
                .putInt(2)
                .putInt(2);
        return png.array();
    }

    /**
     * A GIF of 2 by 2 pixels as {@link ShownPicture#read} keeps one: its header, its logical screen
     * descriptor and its trailer, 14 bytes.
     */
    private static byte[] gif() {
        return utf8("GIF89a\u0002\u0000\u0002\u0000\u0000\u0000\u0000;");
    }

    /** The local names of every element, in document order, read without any DTD. */
    private static List<String> elements(final byte[] svg) throws Exception {
        final XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        final XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(svg));
        final List<String> names = new ArrayList<>();
        while (reader.hasNext()) {
            if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                names.add(reader.getLocalName());
            }
        }
        reader.close();
        return names;
    }

    @Test
    void eachKindOfActiveContentIsRemovedAndNothingItNamesIsFetched() {
        final String url = "http://" + host + "/x";
        // What each crafted SVG holds, and what its cleaned form must not.
        final Map<String, List<String>> crafted = new LinkedHashMap<>();
        crafted.put("<script>console.log('marker')</script>", List.of("script", "marker"));
        crafted.put(
                "<circle r=\"5\" onload=\"console.log('marker')\"/>", List.of("onload", "marker"));
        crafted.put(
                "<foreignObject width=\"10\" height=\"10\"><div"
                        + " xmlns=\"http://www.w3.org/1999/xhtml\">marker</div></foreignObject>",
                List.of("foreignObject", "div", "marker"));
        crafted.put("<style>@import url(" + url + ");</style>", List.of("style", "@import", host));
        crafted.put("<image href=\"" + url + "\" width=\"1\" height=\"1\"/>", List.of(host));
        crafted.put("<use href=\"other.svg#x\"/>", List.of("other.svg"));
        crafted.put("<use xlink:href=\"" + url + "#x\"/>", List.of(host));
        crafted.put(
                "<rect width=\"1\" height=\"1\" style=\"fill:url(" + url + ")\"/>",
                List.of("style", host));
        crafted.put("<rect width=\"1\" height=\"1\" fill=\"url('" + url + "')\"/>", List.of(host));
        crafted.put(
                "<rect width=\"1\" height=\"1\" fill=\"u\\72l(" + url + ")\"/>",
                List.of("\\72", host));
        crafted.put(
                "<a href=\"" + url + "\"><text>marker</text></a>", List.of("<a", "marker", host));
        crafted.put(
                "<set attributeName=\"href\" to=\"" + url + "\"/>",
                List.of("<set", "attributeName", host));
        crafted.put(
                "<animate attributeName=\"fill\" values=\"red;blue\" dur=\"1s\"/>",
                List.of("animate", "dur"));
        crafted.put(
                "<image href=\"data:text/html;base64,"
                        + Base64.getEncoder().encodeToString(utf8("<p>marker</p>"))
                        + "\"/>",
                List.of("data:", "text/html"));
        crafted.put(
                "<image href=\"data:image/svg+xml;base64,"
                        + Base64.getEncoder().encodeToString(utf8("<svg/>"))
                        + "\"/>",
                List.of("data:", "svg+xml"));
        crafted.put(
                "<image href=\"data:image/png;base64,"
                        + Base64.getEncoder().encodeToString(gif())
                        + "\"/>",
                List.of("data:"));
        crafted.put(
                "<use href=\"javascript:console.log('marker')\"/>",
                List.of("javascript", "marker"));
        crafted.put(
                "<rect width=\"1\" height=\"1\" filter=\"image-set('" + url + "' 1x)\"/>",
                List.of("image-set", host));
        // Namespaces rebound, prefixes and bases: none smuggles anything past the allowlist.
        crafted.put(
                "<use xmlns:x=\"http://www.w3.org/1999/xlink\" x:href=\"" + url + "#x\"/>",
                List.of(host));
        crafted.put(
                "<use xmlns:xlink=\"urn:marker\" xlink:href=\"#keep\"/>",
                List.of("urn:marker", "#keep\""));
        crafted.put("<g xml:base=\"" + url + "\"/>", List.of("xml:base", host));
        crafted.put(
                "<g xmlns:s=\"http://www.w3.org/2000/svg\" s:onload=\"console.log('marker')\"/>",
                List.of("onload", "marker"));
        crafted.put(
                "<s:script xmlns:s=\"http://www.w3.org/2000/svg\">console.log('marker')</s:script>",
                List.of("script", "marker"));
        // An image shows a picture of its own only, never a part of this one.
        crafted.put("<image href=\"#keep\" width=\"1\" height=\"1\"/>", List.of("href"));
        crafted.forEach(
                (body, absent) -> {
                    final String cleaned = cleanedText(HEAD + KEPT + body + "</svg>");
                    assertThat(cleaned)
                            .as("%s keeps the drawing", body)
                            .contains(
                                    "<rect id=\"keep\" width=\"10\" height=\"10\" fill=\"red\"/>");
                    for (final String part : absent) {
                        assertThat(cleaned)
                                .as("%s cleaned holds no %s", body, part)
                                .doesNotContain(part);
                    }
                });
        assertThat(requests.get()).as("requests the listener saw").isZero();
    }

    @Test
    void theFormsThatReachOutOrGrowAreRefusedWhole() {
        final String url = "http://" + host + "/x.dtd";
        final StringBuilder laughs =
                new StringBuilder(
                        "<?xml version=\"1.0\"?>\n<!DOCTYPE svg [\n<!ENTITY lol \"lol\">\n");
        for (int level = 1; level <= 9; level++) {
            laughs.append("<!ENTITY lol").append(level).append(" \"");
            laughs.append(("&lol" + (level == 1 ? "" : level - 1) + ";").repeat(10));
            laughs.append("\">\n");
        }
        laughs.append("]>\n").append(HEAD).append("<text>&lol9;</text></svg>");
        final Map<String, String> refused = new LinkedHashMap<>();
        refused.put("a billion laughs", laughs.toString());
        refused.put(
                "a DOCTYPE",
                "<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \""
                        + url
                        + "\">"
                        + HEAD
                        + "</svg>");
        refused.put(
                "an external entity",
                "<!DOCTYPE svg [<!ENTITY ext SYSTEM \""
                        + url
                        + "\">]>"
                        + HEAD
                        + "<text>&ext;</text></svg>");
        refused.put("an entity never declared", HEAD + "<text>&marker;</text></svg>");
        refused.put(
                "a processing instruction",
                "<?xml version=\"1.0\"?><?xml-stylesheet href=\"" + url + "\"?>" + HEAD + "</svg>");
        refused.put("a processing instruction inside", HEAD + "<?marker?></svg>");
        refused.put("a depth of 65", HEAD + "<g>".repeat(64) + "</g>".repeat(64) + "</svg>");
        refused.put("10,001 elements", HEAD + "<rect/>".repeat(ShownSvg.MOST_ELEMENTS) + "</svg>");
        refused.put("html", "<html><body>marker</body></html>");
        refused.put("an svg in another namespace", "<svg xmlns=\"urn:marker\"/>");
        refused.put("broken XML", HEAD + "<rect></svg>");
        refused.forEach(
                (what, svg) ->
                        assertThat(clean(svg)).as(what).isInstanceOf(ShownSvg.Refused.class));
        assertThat(clean(refused.get("a depth of 65")))
                .as("by its depth")
                .isEqualTo(new ShownSvg.Refused("a depth over 64"));
        assertThat(clean(refused.get("10,001 elements")))
                .as("by its elements")
                .isEqualTo(new ShownSvg.Refused("more than 10000 elements"));
        assertThat(clean(refused.get("a processing instruction inside")))
                .as("by its instruction")
                .isEqualTo(new ShownSvg.Refused("a processing instruction"));
        // The JDK's parser reports a DOCTYPE as an event of its own also without DTD support.
        for (final String doctype :
                List.of("a DOCTYPE", "a billion laughs", "an external entity")) {
            assertThat(clean(refused.get(doctype)))
                    .as("%s by its DOCTYPE", doctype)
                    .isEqualTo(new ShownSvg.Refused("a DOCTYPE"));
        }
        assertThat(requests.get()).as("requests the listener saw").isZero();
    }

    @Test
    void aCleanedSvgThatGrowsPastTheBoundStopsThere() {
        final int limit = 64 * 1024;
        // Each quote is written as &quot;, six bytes for one: the input fits, its cleaned form not.
        final byte[] quotes =
                utf8(
                        "<svg xmlns=\"http://www.w3.org/2000/svg\" id='"
                                + "\"".repeat(limit - 100)
                                + "'/>");
        assertThat(quotes.length).as("the input within the bound").isLessThan(limit);
        assertThat(ShownSvg.clean(quotes, limit))
                .as("stopped at the bound")
                .isEqualTo(new ShownSvg.TooLarge(limit));
        assertThat(ShownSvg.clean(quotes, 8L * limit))
                .as("within a larger bound")
                .isInstanceOf(ShownSvg.Cleaned.class);
    }

    /** Groups a0 to a{levels}, each drawing the one before ten times with use. */
    private static String uses(final int levels) {
        final StringBuilder svg = new StringBuilder(HEAD).append("<g id=\"a0\"><rect/></g>");
        for (int level = 1; level <= levels; level++) {
            svg.append("<g id=\"a").append(level).append("\">");
            svg.append(("<use href=\"#a" + (level - 1) + "\"/>").repeat(10));
            svg.append("</g>");
        }
        return svg.append("</svg>").toString();
    }

    private static String filter(final String primitive) {
        return HEAD + "<filter id=\"f\">" + primitive + "</filter></svg>";
    }

    @Test
    void whatCostsTooMuchToDrawIsRefused() {
        assertThat(clean(uses(3)))
                .as("about 3,500 instances drawn by use")
                .isInstanceOf(ShownSvg.Cleaned.class);
        assertThat(clean(uses(4)))
                .as("about 36,000 instances drawn by use")
                .isEqualTo(
                        new ShownSvg.Refused("more than 10000 drawn by use: too costly to draw"));
        assertThat(clean(HEAD + "<g id=\"a\"><use href=\"#a\"/></g></svg>"))
                .as("a use inside what it draws")
                .isEqualTo(new ShownSvg.Refused("a use that leads back to itself"));
        assertThat(
                        clean(
                                HEAD
                                        + "<use id=\"x\" xlink:href=\"#y\"/>"
                                        + "<use id=\"y\" xlink:href=\"#x\"/></svg>"))
                .as("two uses drawing each other")
                .isEqualTo(new ShownSvg.Refused("a use that leads back to itself"));
        final Map<String, String> costly = new LinkedHashMap<>();
        costly.put(
                "octaves", filter("<feTurbulence baseFrequency=\"0.1\" numOctaves=\"1000000\"/>"));
        costly.put("a kernel", filter("<feConvolveMatrix order=\"1000\" kernelMatrix=\"1\"/>"));
        costly.put("a kernel's second side", filter("<feConvolveMatrix order=\"3 1000\"/>"));
        costly.put("a blur", filter("<feGaussianBlur stdDeviation=\"100000\"/>"));
        costly.put("a drop shadow", filter("<feDropShadow stdDeviation=\"5 100000\"/>"));
        costly.put("a morphology", filter("<feMorphology radius=\"5000\"/>"));
        costly.put("octaves not a number", filter("<feTurbulence numOctaves=\"many\"/>"));
        costly.put(
                "a root two billion pixels wide",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"2000000000\"/>");
        costly.put(
                "a root 200 inches high",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" height=\"200in\"/>");
        costly.put(
                "a viewBox 100,000 wide",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100000 10\"/>");
        costly.forEach(
                (what, svg) ->
                        assertThat(clean(svg)).as(what).isInstanceOf(ShownSvg.Refused.class));
        assertThat(
                        clean(
                                filter(
                                        "<feTurbulence numOctaves=\"10\"/>"
                                                + "<feConvolveMatrix order=\"10 10\"/>"
                                                + "<feGaussianBlur stdDeviation=\"1000\"/>"
                                                + "<feMorphology radius=\"1000\"/>")))
                .as("each filter value at its bound")
                .isInstanceOf(ShownSvg.Cleaned.class);
        assertThat(
                        clean(
                                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"16384\""
                                        + " height=\"210mm\" viewBox=\"0 0 16384 16384\"/>"))
                .as("a root at the bound, in millimeters too")
                .isInstanceOfSatisfying(
                        ShownSvg.Cleaned.class,
                        cleaned ->
                                assertThat(cleaned.read())
                                        .isEqualTo(new ShownPicture.Read("svg", 16384, 794)));
    }

    @Test
    void xmlOtherThanOneDotZeroAndCharactersItDoesNotAllowAreRefused() {
        assertThat(
                        clean(
                                "<?xml version=\"1.1\"?>"
                                        + "<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"a&#xC;\">"
                                        + "<text>&#x1;</text></svg>"))
                .as("XML 1.1 with characters 1.0 does not allow")
                .isEqualTo(new ShownSvg.Refused("XML 1.1"));
        assertThat(ShownSvg.xml10(0x1)).as("a control character").isFalse();
        assertThat(ShownSvg.xml10(0xfffe)).as("a noncharacter").isFalse();
        assertThat(ShownSvg.xml10(0xd800)).as("a lone surrogate").isFalse();
        assertThat(ShownSvg.xml10(0x1f600)).as("an emoji").isTrue();
        assertThat(ShownSvg.plain("a\fb")).as("a form feed").isFalse();
    }

    @Test
    void cdataUpperCaseDataUrisAndXlinkAreWrittenAsTheyAreMeant() {
        final String picture = Base64.getEncoder().encodeToString(png());
        final String cleaned =
                cleanedText(
                        HEAD
                                + "<text><![CDATA[a]]]]><![CDATA[>b]]></text>"
                                + "<image href=\"DATA:IMAGE/PNG;BASE64,"
                                + picture
                                + "\"/></svg>");
        assertThat(cleaned)
                .as("CDATA as escaped text, the data URI in lower case")
                .contains("<text>a]]&gt;b</text>")
                .contains("<image href=\"data:image/png;base64," + picture + "\"/>")
                .doesNotContain("CDATA");
    }

    @Test
    void theBoundsThemselvesAreKept() {
        assertThat(clean(HEAD + "<g>".repeat(63) + "</g>".repeat(63) + "</svg>"))
                .as("a depth of 64")
                .isInstanceOf(ShownSvg.Cleaned.class);
        assertThat(clean(HEAD + "<rect/>".repeat(ShownSvg.MOST_ELEMENTS - 1) + "</svg>"))
                .as("10,000 elements")
                .isInstanceOf(ShownSvg.Cleaned.class);
        assertThat(
                        clean(
                                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!-- a chart -->\n"
                                        + HEAD
                                        + "</svg>"))
                .as("the XML declaration and a comment")
                .isInstanceOf(ShownSvg.Cleaned.class);
    }

    @Test
    void aPlainDrawingKeepsItsShapesGradientsTextAndLocalReferences() throws Exception {
        final String picture = Base64.getEncoder().encodeToString(png());
        final String drawing =
                HEAD
                        + "<title>Sales</title><desc>Two bars</desc>"
                        + "<defs><linearGradient id=\"g\" x1=\"0\" y1=\"0\" x2=\"0\" y2=\"1\">"
                        + "<stop offset=\"0\" stop-color=\"#36c\"/><stop offset=\"1\" stop-color=\"#fff\"/>"
                        + "</linearGradient>"
                        + "<marker id=\"arrow\" markerWidth=\"4\" markerHeight=\"4\" refX=\"2\" refY=\"2\""
                        + " orient=\"auto\"><path d=\"M0,0 L4,2 L0,4 z\"/></marker>"
                        + "<clipPath id=\"c\"><rect width=\"40\" height=\"30\"/></clipPath>"
                        + "<filter id=\"f\"><feGaussianBlur stdDeviation=\"1\"/></filter>"
                        + "<pattern id=\"p\" width=\"4\" height=\"4\" patternUnits=\"userSpaceOnUse\">"
                        + "<circle cx=\"2\" cy=\"2\" r=\"1\"/></pattern></defs>"
                        + "<g clip-path=\"url(#c)\" transform=\"translate(1 2) rotate(-5)\">"
                        + "<rect id=\"bar\" x=\"2\" y=\"10\" width=\"8\" height=\"20\" fill=\"url(#g)\""
                        + " style=\"stroke: rgb(0, 0, 0); stroke-width: 0.5; filter: url('#f')\"/>"
                        + "<use href=\"#bar\" x=\"12\"/><use xlink:href=\"#bar\" x=\"24\"/>"
                        + "<polyline points=\"0,0 10,10\" stroke=\"black\" marker-end=\"url(#arrow)\"/>"
                        + "<ellipse cx=\"5\" cy=\"5\" rx=\"2\" ry=\"1\" fill=\"url(#p)\"/>"
                        + "<image width=\"2\" height=\"2\" href=\"data:image/png;base64,"
                        + picture
                        + "\"/>"
                        + "<text x=\"2\" y=\"8\" font-family=\"'Open Sans', sans-serif\">a &lt; b &amp; c"
                        + "<tspan dy=\"1\">Grüße</tspan></text></g></svg>";
        final ShownSvg.Outcome outcome = ShownSvg.clean(utf8(drawing), LIMIT);
        assertThat(outcome).as("cleaned").isInstanceOf(ShownSvg.Cleaned.class);
        final ShownSvg.Cleaned cleaned = (ShownSvg.Cleaned) outcome;
        assertThat(elements(cleaned.bytes()))
                .as("every element kept, in its place")
                .isEqualTo(elements(utf8(drawing)));
        assertThat(new String(cleaned.bytes(), StandardCharsets.UTF_8))
                .as("its paint, references, picture and text")
                .contains("fill=\"url(#g)\"")
                .contains("style=\"stroke: rgb(0, 0, 0); stroke-width: 0.5; filter: url('#f')\"")
                .contains("href=\"#bar\"")
                .contains("xlink:href=\"#bar\"")
                .contains("marker-end=\"url(#arrow)\"")
                .contains("href=\"data:image/png;base64," + picture + "\"")
                .contains("a &lt; b &amp; c")
                .contains("Grüße")
                .contains("<title>Sales</title>");
        assertThat(ShownSvg.clean(cleaned.bytes(), LIMIT))
                .as("cleaned again, the same bytes")
                .isInstanceOfSatisfying(
                        ShownSvg.Cleaned.class,
                        again -> assertThat(again.bytes()).isEqualTo(cleaned.bytes()));
        assertThat(ShownSvg.isClean(cleaned.bytes(), cleaned.read()))
                .as("what the store takes")
                .isTrue();
        assertThat(ShownSvg.isClean(utf8(drawing), cleaned.read()))
                .as("the agent's own bytes are never what the store takes")
                .isFalse();
        assertThat(ShownSvg.isClean(cleaned.bytes(), new ShownPicture.Read("svg", 41, 30)))
                .as("nor another size")
                .isFalse();
    }

    @Test
    void theOutputIsUtf8WithoutADoctypeWhateverTheInputsEncoding() {
        final byte[] utf16 =
                ("<?xml version=\"1.0\" encoding=\"UTF-16\"?>" + HEAD + "<text>Grüße</text></svg>")
                        .getBytes(StandardCharsets.UTF_16);
        final ShownSvg.Outcome outcome = ShownSvg.clean(utf16, LIMIT);
        assertThat(outcome).as("cleaned").isInstanceOf(ShownSvg.Cleaned.class);
        final String text =
                new String(((ShownSvg.Cleaned) outcome).bytes(), StandardCharsets.UTF_8);
        assertThat(text)
                .as("UTF-8, declared so")
                .startsWith(
                        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\"")
                .contains("<text>Grüße</text>")
                .doesNotContain("DOCTYPE");
    }

    @Test
    void theSizeIsReadFromTheRootElseFromTheViewBox() {
        assertThat(ShownSvg.clean(utf8(HEAD + "</svg>"), LIMIT))
                .as("width and height")
                .isInstanceOfSatisfying(
                        ShownSvg.Cleaned.class,
                        cleaned ->
                                assertThat(cleaned.read())
                                        .isEqualTo(new ShownPicture.Read("svg", 40, 30)));
        assertThat(
                        ShownSvg.clean(
                                utf8(
                                        "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"100%\""
                                                + " viewBox=\"0 0 300.4 150\"/>"),
                                LIMIT))
                .as("a width in percent falls back to the viewBox")
                .isInstanceOfSatisfying(
                        ShownSvg.Cleaned.class,
                        cleaned ->
                                assertThat(cleaned.read())
                                        .isEqualTo(new ShownPicture.Read("svg", 300, 150)));
        assertThat(
                        ShownSvg.clean(
                                utf8("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"12px\"/>"),
                                LIMIT))
                .as("pixels named, and no height")
                .isInstanceOfSatisfying(
                        ShownSvg.Cleaned.class,
                        cleaned ->
                                assertThat(cleaned.read())
                                        .isEqualTo(new ShownPicture.Read("svg", 12, null)));
        assertThat(ShownSvg.clean(utf8("<svg xmlns=\"http://www.w3.org/2000/svg\"/>"), LIMIT))
                .as("none stated")
                .isInstanceOfSatisfying(
                        ShownSvg.Cleaned.class,
                        cleaned ->
                                assertThat(cleaned.read())
                                        .isEqualTo(new ShownPicture.Read("svg", null, null)));
    }

    @Test
    void aValueCallsOnlyColorTransformAndFilterFunctionsAndUrlOnlyLocally() {
        assertThat(ShownSvg.valueAllowed("url(#a)")).as("a local url").isTrue();
        assertThat(ShownSvg.valueAllowed("URL( \"#a\" )")).as("quoted, any case").isTrue();
        assertThat(ShownSvg.valueAllowed("rotate(45) translate(1,2)")).as("transforms").isTrue();
        assertThat(ShownSvg.valueAllowed("url(#a) url(x.svg#b)"))
                .as("a second url outside")
                .isFalse();
        assertThat(ShownSvg.valueAllowed("url(#a\"\")")).as("quotes not closing").isFalse();
        assertThat(ShownSvg.valueAllowed("var(--x)")).as("a variable").isFalse();
        assertThat(ShownSvg.valueAllowed("ur/**/l(#a)")).as("a comment").isFalse();
        assertThat(ShownSvg.valueAllowed("(#a)")).as("no function name").isFalse();
        assertThat(ShownSvg.styleAllowed("fill: red; stroke: url(#a)"))
                .as("a plain style")
                .isTrue();
        assertThat(ShownSvg.styleAllowed("fill: red; behavior: marker"))
                .as("a property not kept")
                .isFalse();
        assertThat(ShownSvg.styleAllowed("fill: red; background: url(#a)"))
                .as("background")
                .isFalse();
        assertThat(ShownSvg.href("use", "#a")).as("a local id").isEqualTo("#a");
        assertThat(ShownSvg.href("use", "#xpointer(id('a'))")).as("an xpointer").isNull();
        assertThat(
                        ShownSvg.href(
                                "image",
                                "data:image/gif;base64,"
                                        + Base64.getEncoder().encodeToString(gif())))
                .as("a gif that is one")
                .startsWith("data:image/gif;base64,");
        assertThat(
                        ShownSvg.href(
                                "image",
                                "data:image/png;base64,\n  "
                                        + Base64.getMimeEncoder().encodeToString(png())))
                .as("written without white space")
                .isEqualTo("data:image/png;base64," + Base64.getEncoder().encodeToString(png()));
        assertThat(ShownSvg.href("image", "data:image/png;base64,%41")).as("not base64").isNull();
    }
}
