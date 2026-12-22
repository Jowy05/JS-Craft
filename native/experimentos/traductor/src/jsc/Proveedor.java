package jsc;
/** java.util.ServiceLoader.Provider, que Android 10 no tiene. */
public interface Proveedor<S> extends java.util.function.Supplier<S> { Class<? extends S> type(); }
