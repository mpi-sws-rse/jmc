package scala;

/** The object of the symbols, which is their cache. */
public final class Symbol$ extends UniquenessCache<String, Symbol> {
    public static final Symbol$ MODULE$ = new Symbol$();

    private Symbol$() {}

    @Override
    public Symbol apply(String name) {
        return super.apply(name);
    }

    @Override
    public Symbol valueFromKey(String name) {
        return new Symbol(name);
    }
}
