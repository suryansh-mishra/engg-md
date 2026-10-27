package lld.m05.dependencyinversionandseams.demo;

/** Enum singleton: the language forbids explicit instantiation of an enum class (JLS 8.9). */
public enum EnumSingleton {
    INSTANCE;

    public String describe() {
        return "enum singleton";
    }
}
