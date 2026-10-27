package lld.m01.baseline;

/**
 * Uses only language features that are final in Java 21: records, sealed interfaces and an
 * exhaustive pattern {@code switch}. If the compiler's {@code --release} drops below 21 this
 * file stops compiling, which is the point of pinning the level.
 *
 * <p>Stateless; thread-safe.
 */
public final class LanguageLevelProbe {

    /** A closed set of shapes. Adding a permitted type makes {@link #area} fail to compile. */
    public sealed interface Shape permits Square, Rectangle {}

    public record Square(int side) implements Shape {}

    public record Rectangle(int width, int height) implements Shape {}

    private LanguageLevelProbe() {}

    public static int area(Shape shape) {
        return switch (shape) {
            case Square square -> square.side() * square.side();
            case Rectangle rectangle -> rectangle.width() * rectangle.height();
        };
    }

    /** Record pattern, final in Java 21 (JEP 440). */
    public static String describe(Shape shape) {
        return switch (shape) {
            case Square(int side) -> "square " + side;
            case Rectangle(int width, int height) -> "rectangle " + width + "x" + height;
        };
    }
}
