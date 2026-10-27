package lld.m05.constructionfactoriesandbuilders.demo;

/** Static methods are hidden, not overridden, so a static factory cannot act as a Factory Method. */
public final class HidingDemo {
    private HidingDemo() {
    }

    public static class Parent {
        public static String create() {
            return "Parent.create";
        }

        public String createInstance() {
            return "Parent.createInstance";
        }
    }

    public static class Child extends Parent {
        public static String create() {
            return "Child.create";
        }

        @Override
        public String createInstance() {
            return "Child.createInstance";
        }
    }

    /** Calls the static method through an instance expression: the compile-time type of the variable picks it. */
    @SuppressWarnings("static-access")
    public static String staticViaParentVariable() {
        Parent p = new Child();
        return p.create();
    }

    public static String instanceViaParentVariable() {
        Parent p = new Child();
        return p.createInstance();
    }
}
