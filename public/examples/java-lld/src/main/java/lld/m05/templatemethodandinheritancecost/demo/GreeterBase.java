package lld.m05.templatemethodandinheritancecost.demo;

/**
 * Anti-example: the base-class constructor calls an overridable method. A subclass field is assigned only
 * after the base constructor returns, so the override sees the field's default value.
 */
public abstract class GreeterBase {
    private final String greeting;

    protected GreeterBase() {
        this.greeting = "[" + prefix() + "] hello";
    }

    protected abstract String prefix();

    public String greeting() {
        return greeting;
    }

    public static final class Polite extends GreeterBase {
        private final String prefix;

        public Polite(String prefix) {
            this.prefix = prefix;
        }

        @Override
        protected String prefix() {
            return prefix;
        }
    }
}
