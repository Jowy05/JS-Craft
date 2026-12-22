package jsc;
import java.util.function.Supplier;
public final class ScopedValue<T> {
  static final Object NADA=new Object(); final ThreadLocal<Object> tl=new ThreadLocal<>(){ protected Object initialValue(){ return NADA; } };
  public static <T> ScopedValue<T> newInstance(){ return new ScopedValue<>(); }
  public static <T> Carrier where(ScopedValue<T> k,T v){ return new Carrier(null,k,v); }
  @SuppressWarnings("unchecked") public T get(){ Object o=tl.get(); if(o==NADA) throw new java.util.NoSuchElementException(); return (T)o; }
  public boolean isBound(){ return tl.get()!=NADA; }
  @SuppressWarnings("unchecked") public T orElse(T x){ Object o=tl.get(); return o==NADA?x:(T)o; }
  @SuppressWarnings("unchecked") public <X extends Throwable> T orElseThrow(Supplier<? extends X> s) throws X { Object o=tl.get(); if(o==NADA) throw s.get(); return (T)o; }
  public interface CallableOp<T,X extends Throwable>{ T call() throws X; }
  public static final class Carrier { final Carrier p; final ScopedValue<?> k; final Object v; Carrier(Carrier p,ScopedValue<?> k,Object v){this.p=p;this.k=k;this.v=v;}
    public <T> Carrier where(ScopedValue<T> k,T v){ return new Carrier(this,k,v); }
    public void run(Runnable r){ this.<Object,RuntimeException>call(()->{ r.run(); return null; }); }
    public <R,X extends Throwable> R call(CallableOp<? extends R,X> op) throws X { Object old=k.tl.get(); k.tl.set(v); try { return p==null?op.call():p.<R,X>call(op); } finally { k.tl.set(old); } } }
}
