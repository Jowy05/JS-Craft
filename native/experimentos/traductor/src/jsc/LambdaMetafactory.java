package jsc;
import java.lang.invoke.*;
/** Solo para quien la llama a mano; las lambdas normales las resuelve el convertidor. */
public final class LambdaMetafactory {
  public static final int FLAG_SERIALIZABLE=1, FLAG_MARKERS=2, FLAG_BRIDGES=4;
  static Object crea(Class<?> i,MethodHandle h,Object[] c){ return MethodHandleProxies.asInterfaceInstance(i,c.length==0?h:MethodHandles.insertArguments(h,0,c)); }
  public static CallSite metafactory(MethodHandles.Lookup l,String n,MethodType f,MethodType s,MethodHandle h,MethodType d) throws LambdaConversionException { try { MethodHandle m=MethodHandles.lookup().findStatic(LambdaMetafactory.class,"crea",MethodType.methodType(Object.class,Class.class,MethodHandle.class,Object[].class)); m=MethodHandles.insertArguments(m,0,f.returnType(),h).asCollector(Object[].class,f.parameterCount()).asType(f); return new ConstantCallSite(m); } catch(ReflectiveOperationException e){ throw new LambdaConversionException(e); } }
  public static CallSite altMetafactory(MethodHandles.Lookup l,String n,MethodType f,Object... a) throws LambdaConversionException { return metafactory(l,n,f,(MethodType)a[0],(MethodHandle)a[1],(MethodType)a[2]); }
}
