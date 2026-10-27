package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import java.util.Arrays;
import java.util.List;

/** The 23 Gang of Four patterns, each mapped to the canonical lesson of this course that teaches it. */
public enum PatternCatalog {
    ABSTRACT_FACTORY("Abstract Factory", Family.CREATIONAL, "abstract-factory-and-prototype"),
    BUILDER("Builder", Family.CREATIONAL, "construction-factories-and-builders"),
    FACTORY_METHOD("Factory Method", Family.CREATIONAL, "construction-factories-and-builders"),
    PROTOTYPE("Prototype", Family.CREATIONAL, "abstract-factory-and-prototype"),
    SINGLETON("Singleton", Family.CREATIONAL, "dependency-inversion-and-seams"),

    ADAPTER("Adapter", Family.STRUCTURAL, "adapter-and-facade-at-boundaries"),
    BRIDGE("Bridge", Family.STRUCTURAL, "bridge-and-independent-variation"),
    COMPOSITE("Composite", Family.STRUCTURAL, "composite-and-iterator-contracts"),
    DECORATOR("Decorator", Family.STRUCTURAL, "decorator-chain-and-pipelines"),
    FACADE("Facade", Family.STRUCTURAL, "adapter-and-facade-at-boundaries"),
    FLYWEIGHT("Flyweight", Family.STRUCTURAL, "memento-flyweight-interpreter-and-pattern-coverage"),
    PROXY("Proxy", Family.STRUCTURAL, "proxy-and-controlled-access"),

    CHAIN_OF_RESPONSIBILITY("Chain of Responsibility", Family.BEHAVIORAL, "decorator-chain-and-pipelines"),
    COMMAND("Command", Family.BEHAVIORAL, "command-visitor-and-the-pattern-budget"),
    INTERPRETER("Interpreter", Family.BEHAVIORAL, "memento-flyweight-interpreter-and-pattern-coverage"),
    ITERATOR("Iterator", Family.BEHAVIORAL, "composite-and-iterator-contracts"),
    MEDIATOR("Mediator", Family.BEHAVIORAL, "state-and-mediator"),
    MEMENTO("Memento", Family.BEHAVIORAL, "memento-flyweight-interpreter-and-pattern-coverage"),
    OBSERVER("Observer", Family.BEHAVIORAL, "observer-and-event-listeners"),
    STATE("State", Family.BEHAVIORAL, "state-and-mediator"),
    STRATEGY("Strategy", Family.BEHAVIORAL, "composition-delegation-and-strategy"),
    TEMPLATE_METHOD("Template Method", Family.BEHAVIORAL, "template-method-and-inheritance-cost"),
    VISITOR("Visitor", Family.BEHAVIORAL, "command-visitor-and-the-pattern-budget");

    public enum Family { CREATIONAL, STRUCTURAL, BEHAVIORAL }

    private final String displayName;
    private final Family family;
    private final String lessonSlug;

    PatternCatalog(String displayName, Family family, String lessonSlug) {
        this.displayName = displayName;
        this.family = family;
        this.lessonSlug = lessonSlug;
    }

    public String displayName() {
        return displayName;
    }

    public Family family() {
        return family;
    }

    public String lessonSlug() {
        return lessonSlug;
    }

    public static List<PatternCatalog> inFamily(Family family) {
        return Arrays.stream(values()).filter(p -> p.family == family).toList();
    }
}
