package scala;

public final class Symbol {
    private final String name;

    public Symbol(String name) {
        this.name = name;
    }

    public static Symbol apply(String name) {
        return Symbol$.MODULE$.apply(name);
    }

    public String name() {
        return name;
    }
}
