package jsc;
import java.lang.invoke.*; import java.lang.reflect.*;
/** java.lang.invoke.MethodHandleProxies, que Android no trae. */
public final class MethodHandleProxies {
  public static <T> T asInterfaceInstance(Class<T> c,MethodHandle h){ return c.cast(Proxy.newProxyInstance(c.getClassLoader(),new Class<?>[]{c},(p,m,a)->{
    if(m.getDeclaringClass()==Object.class) return switch(m.getName()){ case "equals"->p==a[0]; case "hashCode"->System.identityHashCode(p); default->c.getName()+"@jsc"; };
    if(m.isDefault()) return InvocationHandler.invokeDefault(p,m,a);
    return h.invokeWithArguments(a==null?new Object[0]:a); })); }
}
