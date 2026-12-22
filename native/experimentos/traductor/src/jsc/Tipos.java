package jsc;
import java.lang.reflect.*; import java.util.Map; import java.util.concurrent.ConcurrentHashMap;
/** De que tipo es el parametro de una lambda. TypeResolver lo saca del interior de Java, que en Android no existe: Trad lo apunta al crear cada una. */
public final class Tipos {
  static final Map<Class<?>,Class<?>> MAPA=new ConcurrentHashMap<>();
  public static void apunta(Object l,Class<?> t){ Class<?> c=l.getClass(); if(!MAPA.containsKey(c)) MAPA.put(c,t); }
  static Class<?> clase(Type t){ return t instanceof Class<?> c?c:t instanceof ParameterizedType p?clase(p.getRawType()):t instanceof WildcardType w?clase(w.getUpperBounds()[0]):null; }
  static Class<?> busca(Class<?> tipo,Class<?> c){ if(c==null||c==Object.class) return null; for(Type g:c.getGenericInterfaces()) if(g instanceof ParameterizedType p&&p.getRawType()==tipo) return clase(p.getActualTypeArguments()[0]); for(Class<?> i:c.getInterfaces()){ Class<?> r=busca(tipo,i); if(r!=null) return r; } return busca(tipo,c.getSuperclass()); }
  public static Class<?> resolveRawArgument(Class<?> tipo,Class<?> sub){ Class<?> r=MAPA.get(sub); if(r==null) r=busca(tipo,sub); if(r==null) throw new IllegalArgumentException("sin tipo apuntado: "+sub); return r; }
}
