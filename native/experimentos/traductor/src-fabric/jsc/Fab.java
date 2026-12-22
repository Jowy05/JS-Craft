package jsc;
import java.net.*; import java.nio.file.*; import java.util.*; import java.util.function.Function; import java.util.jar.*;
import net.fabricmc.fabric.api.event.Event; import net.fabricmc.fabric.impl.base.event.*; import prebake.runtime.RuntimeClassPath;
/** Lo que Fabric hace generando clases al vuelo o mirando de que jar sale una clase, a la manera de Android. */
@SuppressWarnings({"unchecked","rawtypes"}) public final class Fab {
  public static Event createArrayBacked(Class type,Function f){ if(f instanceof CombinedInvokerFactory c&&c.type!=type) throw new IllegalArgumentException("tipo "+c.type+" "+type); ArrayBackedEvent e=new ArrayBackedEvent(type,f); EventFactoryImpl.ARRAY_BACKED_EVENTS.add(e); return e; }
  public static Object newLoop(CombinedInvokerFactory f,Object[] l){ return Bucle.create(f.type,f.method,f.mode.name(),f.passValue,f.threadedParam,f.exceptions.name(),(e,x)->CombinedInvokerFactory.listenerFailed(e,x,f.type.getName()),l); }
  public static void setLoopListeners(CombinedInvokerFactory f,Object loop,Object[] l){ Bucle.setListeners(loop,l); }
  public static int minUnrolled(CombinedInvokerFactory f){ return Integer.MAX_VALUE; }
  public static Object generateUnrolled(CombinedInvokerFactory f,Object[] l){ return null; }
  public static void prepara(){ J.LOCALIZA=RuntimeClassPath::locateClass; }
  public static Throwable gatherExceptions(Throwable e,Throwable prev,Function<Throwable,Throwable> f){ Throwable t=f.apply(e); Throwable c=e; while(c.getCause()!=null&&c.getCause()!=c) c=c.getCause(); Main.O.println("FALLA MOD "+(t==null?"":String.valueOf(t.getMessage()).replaceAll("(?s).*provided by '([^']+)' at '([^']+)'.*","$1 ($2)"))+" | "+c); e.printStackTrace(Main.O); Main.O.flush(); return Boolean.getBoolean("jsc.estricto")?t:prev; }
  public static java.lang.invoke.MethodHandle findLoadedClassHandle(){ return null; }
  public static Path getCodeSource(Class<?> c){ return RuntimeClassPath.locateClass(c); }
  public static Path getCodeSource(URL u,String p){ Path r=RuntimeClassPath.locate(p); if(r!=null) return r; String s=u.getPath(); int i=s.indexOf("!/"); if(i>0) return Path.of(URI.create(s.substring(0,i))); return Path.of(s.substring(0,s.length()-p.length())); }
  public static Manifest readManifest(Class<?> c) throws java.io.IOException { Path p=RuntimeClassPath.locateClass(c); if(p==null) return null; try(JarFile j=new JarFile(p.toFile())){ return j.getManifest(); } }
}
