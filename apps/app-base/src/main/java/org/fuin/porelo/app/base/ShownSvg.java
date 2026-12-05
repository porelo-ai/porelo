package org.fuin.porelo.app.base;

import java.io.ByteArrayInputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.jspecify.annotations.Nullable;

/**
 * An SVG a task shows, parsed on the host and written anew from an allowlist: what is handed on
 * holds shapes, text, gradients, patterns, clips, masks, markers and filters with their geometry
 * and presentation, and nothing that runs or reaches outside the file.
 *
 * <p>Kept: elements of SVG's structure, shapes, text, paint servers, clips, masks, markers and
 * filters (never {@code feImage}); their geometry and presentation attributes. An {@code href} is
 * kept on an {@code image} only as a {@code data:} URI of a PNG, JPEG, WebP or GIF whose bytes are
 * that kind, on every other element only as a local {@code #id}; a CSS function only from a fixed
 * set, {@code url()} only as {@code url(#id)}; a {@code style} attribute only when each of its
 * declarations passes the same rule. Everything else is removed, an element with its whole subtree.
 *
 * <p>Refused: XML other than 1.0, a DOCTYPE, an entity of its own, a processing instruction other
 * than the XML declaration, a character XML 1.0 does not allow, more than {@link #MOST_ELEMENTS}
 * elements, a depth over {@link #MOST_DEPTH}, a root that is no {@code svg}, anything that is no
 * well-formed XML, and what costs too much to draw: {@code use} references that add more than
 * {@link #MOST_INSTANCES} instances or lead back to themselves, a filter value past its bound
 * ({@code numOctaves} and {@code order} 10, {@code stdDeviation} and {@code radius} 1,000), and a
 * root side over {@link #MOST_SIDE} pixels. The cleaned SVG is written into a buffer bounded by the
 * caller's limit and stops the moment it passes it.
 *
 * <p>A cleaned SVG is meant to be shown as an image, never inlined into a page's DOM.
 */
public final class ShownSvg {

    /** The most elements an SVG may hold, removed ones counted. */
    public static final int MOST_ELEMENTS = 10_000;

    /** The deepest an element may lie, the root at 1. */
    public static final int MOST_DEPTH = 64;

    /** The most element instances the {@code use} elements may add when the SVG is drawn. */
    public static final int MOST_INSTANCES = 10_000;

    /**
     * The widest and highest the root may be in pixels, by its width, height or viewBox: the bound
     * a raster picture's sides have.
     */
    public static final int MOST_SIDE = 16_384;

    /**
     * Filter attributes whose cost grows with their value, and the most each of their numbers may
     * be: octaves of noise, the side of a convolution's kernel, a blur's deviation and a
     * morphology's radius.
     */
    static final Map<String, Double> CAPPED =
            Map.of("numOctaves", 10.0, "order", 10.0, "stdDeviation", 1000.0, "radius", 1000.0);

    /** Where a count of instances stops growing; past every bound. */
    private static final long SATURATED = 1L << 40;

    static final String SVG = "http://www.w3.org/2000/svg";

    static final String XLINK = "http://www.w3.org/1999/xlink";

    /** The elements kept, by local name; every other is removed with its subtree. */
    static final Set<String> ELEMENTS =
            Set.of(
                    // Structure.
                    "svg",
                    "g",
                    "defs",
                    "symbol",
                    "use",
                    "title",
                    "desc",
                    "image",
                    // Shapes.
                    "path",
                    "rect",
                    "circle",
                    "ellipse",
                    "line",
                    "polyline",
                    "polygon",
                    // Text.
                    "text",
                    "tspan",
                    "textPath",
                    // Paint servers, clips, masks and markers.
                    "linearGradient",
                    "radialGradient",
                    "stop",
                    "pattern",
                    "clipPath",
                    "mask",
                    "marker",
                    // Filters; feImage, which loads a picture of its own, is not among them.
                    "filter",
                    "feBlend",
                    "feColorMatrix",
                    "feComponentTransfer",
                    "feComposite",
                    "feConvolveMatrix",
                    "feDiffuseLighting",
                    "feDisplacementMap",
                    "feDistantLight",
                    "feDropShadow",
                    "feFlood",
                    "feFuncA",
                    "feFuncB",
                    "feFuncG",
                    "feFuncR",
                    "feGaussianBlur",
                    "feMerge",
                    "feMergeNode",
                    "feMorphology",
                    "feOffset",
                    "fePointLight",
                    "feSpecularLighting",
                    "feSpotLight",
                    "feTile",
                    "feTurbulence");

    /** Presentation attributes, also the properties a {@code style} attribute may set. */
    static final Set<String> PRESENTATION =
            Set.of(
                    "alignment-baseline",
                    "baseline-shift",
                    "clip-path",
                    "clip-rule",
                    "color",
                    "color-interpolation",
                    "color-interpolation-filters",
                    "direction",
                    "display",
                    "dominant-baseline",
                    "fill",
                    "fill-opacity",
                    "fill-rule",
                    "filter",
                    "flood-color",
                    "flood-opacity",
                    "font-family",
                    "font-size",
                    "font-size-adjust",
                    "font-stretch",
                    "font-style",
                    "font-variant",
                    "font-weight",
                    "image-rendering",
                    "isolation",
                    "letter-spacing",
                    "lighting-color",
                    "marker-end",
                    "marker-mid",
                    "marker-start",
                    "mask",
                    "mix-blend-mode",
                    "opacity",
                    "overflow",
                    "paint-order",
                    "shape-rendering",
                    "stop-color",
                    "stop-opacity",
                    "stroke",
                    "stroke-dasharray",
                    "stroke-dashoffset",
                    "stroke-linecap",
                    "stroke-linejoin",
                    "stroke-miterlimit",
                    "stroke-opacity",
                    "stroke-width",
                    "text-anchor",
                    "text-decoration",
                    "text-rendering",
                    "transform-origin",
                    "unicode-bidi",
                    "vector-effect",
                    "visibility",
                    "word-spacing",
                    "writing-mode");

    /**
     * Attributes that name or describe and are never read as CSS: kept as text, without control
     * characters.
     */
    static final Set<String> TEXT =
            Set.of(
                    "id",
                    "class",
                    "role",
                    "aria-label",
                    "aria-labelledby",
                    "aria-describedby",
                    "aria-hidden");

    /** Geometry and the other attributes kept without a namespace, besides presentation. */
    static final Set<String> GEOMETRY =
            Set.of(
                    "version",
                    "baseProfile",
                    "x",
                    "y",
                    "x1",
                    "y1",
                    "x2",
                    "y2",
                    "cx",
                    "cy",
                    "r",
                    "rx",
                    "ry",
                    "fx",
                    "fy",
                    "fr",
                    "width",
                    "height",
                    "d",
                    "points",
                    "pathLength",
                    "viewBox",
                    "preserveAspectRatio",
                    "transform",
                    "dx",
                    "dy",
                    "rotate",
                    "textLength",
                    "lengthAdjust",
                    "startOffset",
                    "method",
                    "spacing",
                    "side",
                    "refX",
                    "refY",
                    "markerWidth",
                    "markerHeight",
                    "markerUnits",
                    "orient",
                    "gradientUnits",
                    "gradientTransform",
                    "spreadMethod",
                    "offset",
                    "patternUnits",
                    "patternContentUnits",
                    "patternTransform",
                    "clipPathUnits",
                    "maskUnits",
                    "maskContentUnits",
                    "filterUnits",
                    "primitiveUnits",
                    "in",
                    "in2",
                    "result",
                    "stdDeviation",
                    "mode",
                    "operator",
                    "k1",
                    "k2",
                    "k3",
                    "k4",
                    "type",
                    "values",
                    "tableValues",
                    "slope",
                    "intercept",
                    "amplitude",
                    "exponent",
                    "kernelMatrix",
                    "order",
                    "divisor",
                    "bias",
                    "targetX",
                    "targetY",
                    "edgeMode",
                    "preserveAlpha",
                    "surfaceScale",
                    "diffuseConstant",
                    "specularConstant",
                    "specularExponent",
                    "azimuth",
                    "elevation",
                    "z",
                    "pointsAtX",
                    "pointsAtY",
                    "pointsAtZ",
                    "limitingConeAngle",
                    "scale",
                    "xChannelSelector",
                    "yChannelSelector",
                    "radius",
                    "baseFrequency",
                    "numOctaves",
                    "seed",
                    "stitchTiles");

    /**
     * The CSS functions a value may call: colors, transforms and filter effects, none of which
     * loads anything; {@code url} only as {@code url(#id)}.
     */
    static final Set<String> FUNCTIONS =
            Set.of(
                    "url",
                    "rgb",
                    "rgba",
                    "hsl",
                    "hsla",
                    "hwb",
                    "lab",
                    "lch",
                    "oklab",
                    "oklch",
                    "matrix",
                    "translate",
                    "translatex",
                    "translatey",
                    "scale",
                    "scalex",
                    "scaley",
                    "rotate",
                    "skewx",
                    "skewy",
                    "blur",
                    "brightness",
                    "contrast",
                    "drop-shadow",
                    "grayscale",
                    "hue-rotate",
                    "invert",
                    "opacity",
                    "saturate",
                    "sepia");

    private static final String ID = "[A-Za-z_][A-Za-z0-9_.:-]*";

    private static final Pattern LOCAL = Pattern.compile("#" + ID);

    private static final Pattern URL =
            Pattern.compile("url\\(\\s*(['\"]?)#" + ID + "\\1\\s*\\)", Pattern.CASE_INSENSITIVE);

    private static final Pattern DATA =
            Pattern.compile(
                    "data:image/(png|jpeg|webp|gif);base64,([A-Za-z0-9+/=\\s]*)",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern NUMBER =
            Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");

    /** A length: a number and an absolute unit, or none. */
    private static final Pattern LENGTH =
            Pattern.compile(
                    "\\s*([+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)"
                            + "(px|in|cm|mm|pt|pc|q)?\\s*",
                    Pattern.CASE_INSENSITIVE);

    /** A percentage, which states no size of its own. */
    private static final Pattern PERCENT =
            Pattern.compile("\\s*[+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)%\\s*");

    /** CSS pixels per unit of {@link #LENGTH}. */
    private static final Map<String, Double> UNITS =
            Map.of(
                    "px", 1.0,
                    "in", 96.0,
                    "cm", 96.0 / 2.54,
                    "mm", 96.0 / 25.4,
                    "pt", 96.0 / 72.0,
                    "pc", 16.0,
                    "q", 96.0 / 101.6);

    private static final String TOO_COSTLY = "too costly to draw";

    private ShownSvg() {}

    /** What cleaning an SVG came to. */
    public sealed interface Outcome permits Cleaned, Refused, TooLarge {}

    /**
     * The SVG as written anew.
     *
     * @param bytes UTF-8, with no DOCTYPE.
     * @param width Its width in pixels, from its root's {@code width}, else its {@code viewBox}, or
     *     {@code null} when it states none.
     * @param height Its height in pixels, read the same way.
     */
    public record Cleaned(byte[] bytes, @Nullable Integer width, @Nullable Integer height)
            implements Outcome {

        /**
         * Returns it as a read picture.
         *
         * @return Kind svg and its size.
         */
        public ShownPicture.Read read() {
            return new ShownPicture.Read("svg", width, height);
        }
    }

    /**
     * An SVG refused whole.
     *
     * @param why What it held.
     */
    public record Refused(String why) implements Outcome {}

    /**
     * An SVG whose cleaned form passed the bound; writing it stopped there.
     *
     * @param limit The bound in bytes.
     */
    public record TooLarge(long limit) implements Outcome {}

    /**
     * Parses the bytes and writes the SVG anew from the allowlist, at most {@code limit} bytes of
     * it: past that it stops at once.
     *
     * @param bytes The file as it was taken, already bounded in size.
     * @param limit The most bytes the cleaned SVG may have.
     * @return It cleaned, why it is refused, or that it grew past the bound.
     */
    public static Outcome clean(final byte[] bytes, final long limit) {
        try {
            return new Cleaner(limit).run(bytes);
        } catch (Stop stop) {
            return stop.outcome;
        } catch (XMLStreamException | RuntimeException ex) {
            // Whatever the parser throws on hostile input refuses it, never keeps it.
            return new Refused("not well-formed XML");
        }
    }

    /**
     * Returns whether the bytes are an SVG as {@link #clean} writes it, of the size given: cleaning
     * them again gives them back unchanged.
     *
     * @param bytes The bytes to keep.
     * @param read What they were said to be.
     * @return Whether they are cleaned.
     */
    public static boolean isClean(final byte[] bytes, final ShownPicture.Read read) {
        return "svg".equals(read.kind())
                && clean(bytes, bytes.length) instanceof Cleaned cleaned
                && Arrays.equals(cleaned.bytes(), bytes)
                && Objects.equals(cleaned.width(), read.width())
                && Objects.equals(cleaned.height(), read.height());
    }

    /**
     * Returns whether an attribute value calls only allowed CSS functions, {@code url} only as
     * {@code url(#id)}, and holds no escape, comment or at-rule that could hide another.
     */
    static boolean valueAllowed(final String value) {
        if (!plain(value)
                || value.indexOf('\\') >= 0
                || value.contains("/*")
                || value.indexOf('@') >= 0
                || value.indexOf('<') >= 0) {
            return false;
        }
        for (int open = value.indexOf('('); open >= 0; open = value.indexOf('(', open + 1)) {
            int start = open;
            while (start > 0 && name(value.charAt(start - 1))) {
                start--;
            }
            final String function = value.substring(start, open).toLowerCase(Locale.ROOT);
            if (!FUNCTIONS.contains(function)) {
                return false;
            }
            if ("url".equals(function)) {
                final Matcher url = URL.matcher(value);
                url.region(start, value.length());
                if (!url.lookingAt()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Returns a style attribute when every declaration sets a presentation property allowed. */
    static boolean styleAllowed(final String value) {
        if (!valueAllowed(value)) {
            return false;
        }
        for (final String declaration : value.split(";", -1)) {
            if (declaration.isBlank()) {
                continue;
            }
            final int colon = declaration.indexOf(':');
            if (colon < 0
                    || !PRESENTATION.contains(
                            declaration.substring(0, colon).strip().toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns the reference of an element as it is kept: on an {@code image} only a raster {@code
     * data:} URI without whitespace whose bytes are the kind it names, on every other element only
     * a local {@code #id}; {@code null} when removed.
     */
    static @Nullable String href(final String element, final String value) {
        if (!"image".equals(element)) {
            return LOCAL.matcher(value).matches() ? value : null;
        }
        final Matcher data = DATA.matcher(value.strip());
        if (!data.matches()) {
            return null;
        }
        final String kind = data.group(1).toLowerCase(Locale.ROOT);
        final String encoded = data.group(2).replaceAll("\\s", "");
        final byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        final ShownPicture.Read read = ShownPicture.read(decoded);
        if (!read.kept() || !kind.equals(read.kind())) {
            return null;
        }
        return "data:image/" + kind + ";base64," + encoded;
    }

    /** Returns whether a value holds no control character but tab, line feed and return. */
    static boolean plain(final String value) {
        return value.codePoints()
                .noneMatch(
                        point ->
                                Character.isISOControl(point)
                                        && point != '\t'
                                        && point != '\n'
                                        && point != '\r');
    }

    /** Returns whether XML 1.0 allows the character in text and attribute values. */
    static boolean xml10(final int point) {
        return point == 0x9
                || point == 0xa
                || point == 0xd
                || (point >= 0x20 && point <= 0xd7ff)
                || (point >= 0xe000 && point <= 0xfffd)
                || (point >= 0x10000 && point <= 0x10ffff);
    }

    private static boolean name(final char character) {
        return (character >= 'a' && character <= 'z')
                || (character >= 'A' && character <= 'Z')
                || (character >= '0' && character <= '9')
                || character == '-'
                || character == '_';
    }

    /** Ends a pass with what it came to; carries no stack trace. */
    private static final class Stop extends Exception {

        private static final long serialVersionUID = 1L;

        private final transient Outcome outcome;

        Stop(final Outcome outcome) {
            super(null, null, false, false);
            this.outcome = outcome;
        }
    }

    /** UTF-8 bytes written straight into one buffer that never grows past the bound. */
    private static final class Out {

        private final long limit;
        private byte[] buffer = new byte[8192];
        private int size;

        Out(final long limit) {
            this.limit = limit;
        }

        void ascii(final String text) throws Stop {
            for (int index = 0; index < text.length(); index++) {
                add(text.charAt(index));
            }
        }

        void codePoint(final int point) throws Stop {
            if (!xml10(point)) {
                throw new Stop(new Refused("a character XML 1.0 does not allow"));
            }
            if (point < 0x80) {
                add(point);
            } else if (point < 0x800) {
                add(0xc0 | (point >> 6));
                add(0x80 | (point & 0x3f));
            } else if (point < 0x10000) {
                add(0xe0 | (point >> 12));
                add(0x80 | ((point >> 6) & 0x3f));
                add(0x80 | (point & 0x3f));
            } else {
                add(0xf0 | (point >> 18));
                add(0x80 | ((point >> 12) & 0x3f));
                add(0x80 | ((point >> 6) & 0x3f));
                add(0x80 | (point & 0x3f));
            }
        }

        private void add(final int value) throws Stop {
            if (size >= limit) {
                throw new Stop(new TooLarge(limit));
            }
            if (size == buffer.length) {
                final long grown = Math.min(Math.min(limit, Integer.MAX_VALUE - 16L), 2L * size);
                buffer = Arrays.copyOf(buffer, (int) Math.max(grown, size + 1L));
            }
            buffer[size++] = (byte) value;
        }

        byte[] bytes() {
            return Arrays.copyOf(buffer, size);
        }
    }

    /** One kept element, for following {@code use} references after the pass. */
    private static final class Node {
        private final List<Integer> children = new ArrayList<>();
        private final boolean use;
        private @Nullable String href;
        private @Nullable String xlinkHref;

        Node(final boolean use) {
            this.use = use;
        }
    }

    /** One pass over one SVG; not shared. */
    private static final class Cleaner {

        private final Out out;
        private int depth;
        private int elements;

        /** The depth of the element being removed with its subtree, 0 when none. */
        private int removing;

        /** Whether the last start tag written still waits for its {@code >}. */
        private boolean open;

        private @Nullable Double wide;
        private @Nullable Double high;
        private double @Nullable [] box;

        private final List<Node> nodes = new ArrayList<>();
        private final Map<String, Integer> ids = new HashMap<>();

        /** The kept elements open now, innermost first, by their index in {@link #nodes}. */
        private final Deque<Integer> path = new ArrayDeque<>();

        Cleaner(final long limit) {
            this.out = new Out(limit);
        }

        Outcome run(final byte[] bytes) throws XMLStreamException, Stop {
            final XMLStreamReader reader =
                    factory().createXMLStreamReader(new ByteArrayInputStream(bytes));
            try {
                final String version = reader.getVersion();
                if (version != null && !"1.0".equals(version)) {
                    return new Refused("XML " + version);
                }
                out.ascii("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
                while (reader.hasNext()) {
                    final int event = reader.next();
                    switch (event) {
                        case XMLStreamConstants.DTD,
                                XMLStreamConstants.ENTITY_DECLARATION,
                                XMLStreamConstants.NOTATION_DECLARATION -> {
                            return new Refused("a DOCTYPE");
                        }
                        case XMLStreamConstants.PROCESSING_INSTRUCTION -> {
                            return new Refused("a processing instruction");
                        }
                        case XMLStreamConstants.ENTITY_REFERENCE -> {
                            final String predefined = predefined(reader.getLocalName());
                            if (predefined == null) {
                                return new Refused("an entity");
                            }
                            text(predefined);
                        }
                        case XMLStreamConstants.START_ELEMENT -> start(reader);
                        case XMLStreamConstants.END_ELEMENT -> end(reader);
                        case XMLStreamConstants.CHARACTERS,
                                XMLStreamConstants.CDATA,
                                XMLStreamConstants.SPACE ->
                                text(reader.getText());
                        default -> {
                            // Comments and the document's end: nothing kept.
                        }
                    }
                }
            } finally {
                reader.close();
            }
            if (elements == 0 || depth != 0) {
                return new Refused("no svg");
            }
            instances();
            out.ascii("\n");
            return new Cleaned(out.bytes(), side(wide, 2), side(high, 3));
        }

        private void start(final XMLStreamReader reader) throws Stop {
            depth++;
            elements++;
            if (elements > MOST_ELEMENTS) {
                throw new Stop(new Refused("more than " + MOST_ELEMENTS + " elements"));
            }
            if (depth > MOST_DEPTH) {
                throw new Stop(new Refused("a depth over " + MOST_DEPTH));
            }
            final String local = reader.getLocalName();
            final boolean svg =
                    SVG.equals(reader.getNamespaceURI()) || empty(reader.getNamespaceURI());
            if (depth == 1 && !(svg && "svg".equals(local))) {
                throw new Stop(new Refused("no svg"));
            }
            if (removing > 0) {
                return;
            }
            if (!svg || !ELEMENTS.contains(local)) {
                removing = depth;
                return;
            }
            close();
            final Node node = new Node("use".equals(local));
            final Integer parent = path.peek();
            if (parent != null) {
                nodes.get(parent).children.add(nodes.size());
            }
            path.push(nodes.size());
            nodes.add(node);
            out.ascii("<" + local);
            if (depth == 1) {
                out.ascii(" xmlns=\"" + SVG + "\" xmlns:xlink=\"" + XLINK + "\"");
            }
            for (int index = 0; index < reader.getAttributeCount(); index++) {
                attribute(
                        local,
                        node,
                        reader.getAttributeNamespace(index),
                        reader.getAttributeLocalName(index),
                        reader.getAttributeValue(index));
            }
            open = true;
        }

        private void attribute(
                final String element,
                final Node node,
                final @Nullable String namespace,
                final String local,
                final String value)
                throws Stop {
            final String name;
            final @Nullable String kept;
            if ("href".equals(local) && (empty(namespace) || XLINK.equals(namespace))) {
                name = empty(namespace) ? "href" : "xlink:href";
                kept = href(element, value);
            } else if (empty(namespace) && "style".equals(local)) {
                name = "style";
                kept = styleAllowed(value) ? value : null;
            } else if (empty(namespace) && TEXT.contains(local)) {
                name = local;
                kept = plain(value) ? value : null;
            } else if (empty(namespace)
                    && (GEOMETRY.contains(local) || PRESENTATION.contains(local))) {
                name = local;
                kept = valueAllowed(value) ? value : null;
            } else if (XMLConstants.XML_NS_URI.equals(namespace)
                    && ("space".equals(local) || "lang".equals(local))) {
                name = "xml:" + local;
                kept = plain(value) ? value : null;
            } else {
                return;
            }
            if (kept == null) {
                return;
            }
            final Double cap = CAPPED.get(name);
            if (cap != null && !within(kept, cap)) {
                throw new Stop(new Refused(name + " over " + cap.intValue() + ": " + TOO_COSTLY));
            }
            if (depth == 1 && !rootSize(name, kept)) {
                return;
            }
            switch (name) {
                case "id" -> ids.putIfAbsent(kept, nodes.size() - 1);
                case "href" -> node.href = kept;
                case "xlink:href" -> node.xlinkHref = kept;
                default -> {}
            }
            out.ascii(" " + name + "=\"");
            escape(kept, true);
            out.ascii("\"");
        }

        /**
         * Reads the root's width, height and viewBox: refuses a side over {@link #MOST_SIDE} and
         * answers whether the attribute is kept; a width or height in a unit that states no size of
         * its own on this page (em, ex, ...) is removed, a percentage kept.
         */
        private boolean rootSize(final String name, final String value) throws Stop {
            switch (name) {
                case "width", "height" -> {
                    if (PERCENT.matcher(value).matches()) {
                        return true;
                    }
                    final Matcher length = LENGTH.matcher(value);
                    if (!length.matches()) {
                        return false;
                    }
                    final String unit =
                            length.group(2) == null
                                    ? "px"
                                    : length.group(2).toLowerCase(Locale.ROOT);
                    final double pixels =
                            Double.parseDouble(length.group(1))
                                    * Objects.requireNonNull(UNITS.get(unit), "a unit of LENGTH");
                    tooWide(pixels);
                    if ("width".equals(name)) {
                        wide = pixels;
                    } else {
                        high = pixels;
                    }
                    return true;
                }
                case "viewBox" -> {
                    final String[] parts = value.strip().split("[\\s,]+");
                    if (parts.length != 4) {
                        return false;
                    }
                    final double[] numbers = new double[4];
                    for (int index = 0; index < 4; index++) {
                        if (!NUMBER.matcher(parts[index]).matches()) {
                            return false;
                        }
                        numbers[index] = Double.parseDouble(parts[index]);
                    }
                    tooWide(numbers[2]);
                    tooWide(numbers[3]);
                    box = numbers;
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }

        private void tooWide(final double pixels) throws Stop {
            if (!Double.isFinite(pixels) || pixels > MOST_SIDE) {
                throw new Stop(new Refused("a side over " + MOST_SIDE + " pixels"));
            }
        }

        private void end(final XMLStreamReader reader) throws Stop {
            if (removing > 0) {
                if (removing == depth) {
                    removing = 0;
                }
            } else {
                if (open) {
                    out.ascii("/>");
                    open = false;
                } else {
                    out.ascii("</" + reader.getLocalName() + ">");
                }
                path.pop();
            }
            depth--;
        }

        private void text(final String text) throws Stop {
            if (depth < 1 || removing > 0 || text.isEmpty()) {
                return;
            }
            close();
            escape(text, false);
        }

        private void close() throws Stop {
            if (open) {
                out.ascii(">");
                open = false;
            }
        }

        private void escape(final String text, final boolean attribute) throws Stop {
            int index = 0;
            while (index < text.length()) {
                final int point = text.codePointAt(index);
                index += Character.charCount(point);
                switch (point) {
                    case '&' -> out.ascii("&amp;");
                    case '<' -> out.ascii("&lt;");
                    case '>' -> out.ascii("&gt;");
                    case '"' -> out.ascii(attribute ? "&quot;" : "\"");
                    case '\r' -> out.ascii("&#13;");
                    case '\n' -> out.ascii(attribute ? "&#10;" : "\n");
                    case '\t' -> out.ascii(attribute ? "&#9;" : "\t");
                    default -> out.codePoint(point);
                }
            }
        }

        /**
         * Counts the element instances the {@code use} elements add when drawn, following each
         * {@code href="#id"} through the kept tree; refuses more than {@link #MOST_INSTANCES} and a
         * reference that leads back to itself. Walked with a stack of its own, never by recursion.
         */
        private void instances() throws Stop {
            final int count = nodes.size();
            final List<List<Integer>> next = new ArrayList<>(count);
            for (final Node node : nodes) {
                final List<Integer> each = new ArrayList<>(node.children);
                // SVG 2: href wins over xlink:href.
                final String target = node.href != null ? node.href : node.xlinkHref;
                if (node.use && target != null) {
                    final Integer referred = ids.get(target.substring(1));
                    if (referred != null) {
                        each.add(referred);
                    }
                }
                next.add(each);
            }
            final long[] weight = new long[count];
            final byte[] state = new byte[count];
            final Deque<int[]> stack = new ArrayDeque<>();
            state[0] = 1;
            stack.push(new int[] {0, 0});
            while (!stack.isEmpty()) {
                final int[] frame = stack.element();
                final List<Integer> each = next.get(frame[0]);
                if (frame[1] < each.size()) {
                    final int following = each.get(frame[1]++);
                    if (state[following] == 1) {
                        throw new Stop(new Refused("a use that leads back to itself"));
                    }
                    if (state[following] == 0) {
                        state[following] = 1;
                        stack.push(new int[] {following, 0});
                    }
                } else {
                    long total = 1;
                    for (final int following : each) {
                        total = Math.min(SATURATED, total + weight[following]);
                    }
                    weight[frame[0]] = total;
                    state[frame[0]] = 2;
                    stack.pop();
                }
            }
            if (weight[0] - count > MOST_INSTANCES) {
                throw new Stop(
                        new Refused(
                                "more than " + MOST_INSTANCES + " drawn by use: " + TOO_COSTLY));
            }
        }

        /** Pixels from a length, else from the viewBox's side at {@code part}; null for none. */
        private @Nullable Integer side(final @Nullable Double length, final int part) {
            if (length != null) {
                return whole(length);
            }
            return box == null ? null : whole(box[part]);
        }
    }

    /** Pixels as a whole number, at least 1; {@code null} for none. */
    private static @Nullable Integer whole(final double value) {
        if (!(value > 0) || value > MOST_SIDE) {
            return null;
        }
        return (int) Math.max(1, Math.round(value));
    }

    /** Returns whether every number of a value lies within the cap, and it holds only numbers. */
    private static boolean within(final String value, final double cap) {
        final String[] parts = value.strip().split("[\\s,]+");
        for (final String part : parts) {
            if (!NUMBER.matcher(part).matches() || Math.abs(Double.parseDouble(part)) > cap) {
                return false;
            }
        }
        return true;
    }

    private static @Nullable String predefined(final String name) {
        return switch (name) {
            case "lt" -> "<";
            case "gt" -> ">";
            case "amp" -> "&";
            case "apos" -> "'";
            case "quot" -> "\"";
            default -> null;
        };
    }

    private static boolean empty(final @Nullable String namespace) {
        return namespace == null || namespace.isEmpty();
    }

    /**
     * The JDK's own StAX parser, never one a system property names: no DTD, no external entity, no
     * entity replaced beyond XML's five, nothing fetched.
     */
    private static XMLInputFactory factory() {
        final XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, false);
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setXMLResolver(
                (publicId, systemId, base, namespace) -> {
                    throw new XMLStreamException("no external entity is read: " + systemId);
                });
        return factory;
    }
}
